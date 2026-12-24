package com.hms.service.checksheet.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hms.common.core.BizCode;
import com.hms.common.exception.BizException;
import com.hms.common.util.SnowflakeIdWorker;
import com.hms.dao.entity.AuditLog;
import com.hms.dao.entity.CheckSheetPrintConfig;
import com.hms.dao.entity.CheckSheetTemplate;
import com.hms.dao.entity.CheckSheetTemplateItem;
import com.hms.dao.mapper.AuditLogMapper;
import com.hms.dao.mapper.CheckSheetPrintConfigMapper;
import com.hms.dao.mapper.CheckSheetTemplateItemMapper;
import com.hms.dao.mapper.CheckSheetTemplateMapper;
import com.hms.dao.vo.TemplateItemCount;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import com.hms.service.checksheet.CheckSheetDict;
import com.hms.service.checksheet.CheckSheetTemplateService;
import com.hms.service.checksheet.dto.CheckSheetActiveDTO;
import com.hms.service.checksheet.dto.CheckSheetCopyDTO;
import com.hms.service.checksheet.dto.CheckSheetDefaultDTO;
import com.hms.service.checksheet.dto.CheckSheetPrintConfigDTO;
import com.hms.service.checksheet.dto.CheckSheetTemplateItemDTO;
import com.hms.service.checksheet.dto.CheckSheetTemplateSaveDTO;
import com.hms.service.checksheet.vo.CheckSheetPrintConfigVO;
import com.hms.service.checksheet.vo.CheckSheetRenderVO;
import com.hms.service.checksheet.vo.CheckSheetTemplateItemVO;
import com.hms.service.checksheet.vo.CheckSheetTemplateListVO;
import com.hms.service.checksheet.vo.CheckSheetTemplateVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 检查单模板服务实现。
 *
 * <p>核心约定：
 * <ul>
 *   <li>保存为一次事务：主表 -> 默认互斥 -> 明细全量替换 -> 打印参数 upsert -> 审计与缓存失效；</li>
 *   <li>引用名称 / 编码 / 科室以主数据现值回填，不信任前端；</li>
 *   <li>模板详情与默认模板命中结果走 Redis 缓存（Redis 不可用时自动降级直查 DB）。</li>
 * </ul>
 *
 * @author hms
 */
@Slf4j
@Service
public class CheckSheetTemplateServiceImpl implements CheckSheetTemplateService {

    private static final String TEMPLATE_CACHE_PREFIX = "checkSheet:template:";
    private static final String DEFAULT_CACHE_PREFIX = "checkSheet:default:";
    private static final long TEMPLATE_CACHE_MINUTES = 10L;

    private static final BigDecimal DEFAULT_MARGIN = new BigDecimal("15.0");
    private static final BigDecimal MIN_MARGIN = BigDecimal.ZERO;
    private static final BigDecimal MAX_MARGIN = new BigDecimal("50");

    private final CheckSheetTemplateMapper templateMapper;
    private final CheckSheetTemplateItemMapper itemMapper;
    private final CheckSheetPrintConfigMapper printConfigMapper;
    private final AuditLogMapper auditLogMapper;
    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();

    public CheckSheetTemplateServiceImpl(CheckSheetTemplateMapper templateMapper,
                                         CheckSheetTemplateItemMapper itemMapper,
                                         CheckSheetPrintConfigMapper printConfigMapper,
                                         AuditLogMapper auditLogMapper,
                                         JdbcTemplate jdbc,
                                         StringRedisTemplate redisTemplate,
                                         ObjectMapper objectMapper) {
        this.templateMapper = templateMapper;
        this.itemMapper = itemMapper;
        this.printConfigMapper = printConfigMapper;
        this.auditLogMapper = auditLogMapper;
        this.jdbc = jdbc;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    // ================================================================== 分页 / 详情

    @Override
    public Map<String, Object> page(int current, int size, String templateName, String templateCode,
                                    String hospitalId, Integer examinationCategory,
                                    Integer activeFlag, Integer defaultFlag) {
        int pn = Math.max(current, 1);
        int ps = Math.min(Math.max(size, 1), 200);
        long total = templateMapper.selectCount(pageWrapper(templateName, templateCode, hospitalId,
                examinationCategory, activeFlag, defaultFlag));
        List<CheckSheetTemplateListVO> records = new ArrayList<>();
        if (total > 0) {
            long offset = (long) (pn - 1) * ps;
            List<CheckSheetTemplate> rows = templateMapper.selectList(pageWrapper(templateName, templateCode,
                    hospitalId, examinationCategory, activeFlag, defaultFlag)
                    .orderByAsc(CheckSheetTemplate::getSort)
                    .orderByDesc(CheckSheetTemplate::getCreateTime)
                    .last("LIMIT " + offset + "," + ps));
            Map<Long, Integer> countMap = new HashMap<>();
            if (!rows.isEmpty()) {
                List<Long> ids = rows.stream().map(CheckSheetTemplate::getCheckSheetTemplateId).collect(Collectors.toList());
                for (TemplateItemCount c : templateMapper.countItemsByTemplateIds(ids)) {
                    if (c != null && c.getTemplateId() != null) {
                        countMap.put(c.getTemplateId(), c.getItemCount() == null ? 0 : c.getItemCount());
                    }
                }
            }
            for (CheckSheetTemplate t : rows) {
                CheckSheetTemplateListVO vo = new CheckSheetTemplateListVO();
                vo.setCheckSheetTemplateId(str(t.getCheckSheetTemplateId()));
                vo.setTemplateCode(t.getTemplateCode());
                vo.setTemplateName(t.getTemplateName());
                vo.setAlphabet(t.getAlphabet());
                vo.setHospitalId(t.getHospitalId());
                vo.setHospitalName(t.getHospitalName());
                vo.setExaminationCategory(t.getExaminationCategory());
                vo.setExaminationCategoryName(t.getExaminationCategoryName());
                vo.setSexLimit(t.getSexLimit());
                vo.setSexLimitName(t.getSexLimitName());
                vo.setMaritalStatus(t.getMaritalStatus());
                vo.setMaritalStatusName(t.getMaritalStatusName());
                vo.setDefaultFlag(t.getDefaultFlag());
                vo.setDefaultFlagName(t.getDefaultFlagName());
                vo.setActiveFlag(t.getActiveFlag());
                vo.setActiveFlagName(t.getActiveFlagName());
                vo.setSort(t.getSort());
                vo.setMemo(t.getMemo());
                vo.setItemCount(countMap.getOrDefault(t.getCheckSheetTemplateId(), 0));
                vo.setCreateTime(t.getCreateTime());
                vo.setUpdateTime(t.getUpdateTime());
                records.add(vo);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", records);
        out.put("total", total);
        out.put("current", pn);
        out.put("size", ps);
        return out;
    }

    private LambdaQueryWrapper<CheckSheetTemplate> pageWrapper(String templateName, String templateCode,
                                                               String hospitalId, Integer examinationCategory,
                                                               Integer activeFlag, Integer defaultFlag) {
        LambdaQueryWrapper<CheckSheetTemplate> w = new LambdaQueryWrapper<>();
        if (notBlank(templateName)) {
            w.like(CheckSheetTemplate::getTemplateName, templateName.trim());
        }
        if (notBlank(templateCode)) {
            w.like(CheckSheetTemplate::getTemplateCode, templateCode.trim());
        }
        if (notBlank(hospitalId)) {
            w.eq(CheckSheetTemplate::getHospitalId, hospitalId.trim());
        }
        if (examinationCategory != null) {
            w.eq(CheckSheetTemplate::getExaminationCategory, examinationCategory);
        }
        if (activeFlag != null) {
            w.eq(CheckSheetTemplate::getActiveFlag, activeFlag);
        }
        if (defaultFlag != null) {
            w.eq(CheckSheetTemplate::getDefaultFlag, defaultFlag);
        }
        return w;
    }

    @Override
    public CheckSheetTemplateVO detail(String id) {
        Long templateId = requireId(id);
        CheckSheetTemplateVO cached = cacheGetTemplate(templateId);
        if (cached != null) {
            return cached;
        }
        CheckSheetTemplate t = templateMapper.selectById(templateId);
        if (t == null) {
            throw new BizException(BizCode.PARAM_NOT_FOUND, "模板不存在");
        }
        List<CheckSheetTemplateItem> items = itemMapper.selectList(new LambdaQueryWrapper<CheckSheetTemplateItem>()
                .eq(CheckSheetTemplateItem::getCheckSheetTemplateId, templateId)
                .orderByAsc(CheckSheetTemplateItem::getSort)
                .orderByAsc(CheckSheetTemplateItem::getItemId));
        CheckSheetPrintConfig cfg = printConfigMapper.selectOne(new LambdaQueryWrapper<CheckSheetPrintConfig>()
                .eq(CheckSheetPrintConfig::getCheckSheetTemplateId, templateId)
                .last("LIMIT 1"));
        CheckSheetTemplateVO vo = toTemplateVO(t, items, cfg);
        cachePutTemplate(templateId, vo);
        return vo;
    }

    // ================================================================== 保存（核心事务）

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String save(CheckSheetTemplateSaveDTO dto) {
        if (dto == null) {
            throw new BizException(BizCode.PARAM_ERROR, "保存内容不能为空");
        }
        // ---------- 1 校验 ----------
        String name = trim(dto.getTemplateName());
        if (name.isEmpty()) {
            throw new BizException(BizCode.PARAM_ERROR, "模板名称不能为空");
        }
        if (name.length() > 100) {
            throw new BizException(BizCode.PARAM_ERROR, "模板名称不能超过100字");
        }
        Long id = parseId(dto.getCheckSheetTemplateId());
        CheckSheetTemplate existing = null;
        if (id != null) {
            existing = templateMapper.selectById(id);
            if (existing == null) {
                throw new BizException(BizCode.PARAM_NOT_FOUND, "模板不存在");
            }
        }
        String hospitalId = trimToNull(dto.getHospitalId());
        Integer category = dto.getExaminationCategory();

        // 规则 1：同院区 + 同体检类别内名称唯一（排除自身）
        Long dupName = templateMapper.selectCount(duplicateNameWrapper(name, hospitalId, category, id));
        if (dupName != null && dupName > 0) {
            throw new BizException(BizCode.PARAM_ERROR, "模板名称已存在");
        }

        // 规则 2：模板编码唯一
        String code = trim(dto.getTemplateCode());
        if (code.length() > 32) {
            throw new BizException(BizCode.PARAM_ERROR, "模板编码不能超过32位");
        }
        if (id != null && code.isEmpty()) {
            code = existing.getTemplateCode();
        }
        if (id == null && code.isEmpty()) {
            code = generateCode();
        }
        if (!code.isEmpty()) {
            LambdaQueryWrapper<CheckSheetTemplate> cw = new LambdaQueryWrapper<CheckSheetTemplate>()
                    .eq(CheckSheetTemplate::getTemplateCode, code);
            if (id != null) {
                cw.ne(CheckSheetTemplate::getCheckSheetTemplateId, id);
            }
            Long dupCode = templateMapper.selectCount(cw);
            if (dupCode != null && dupCode > 0) {
                throw new BizException(BizCode.PARAM_ERROR, "模板编码已存在");
            }
        }

        // 规则 7：性别 / 婚姻限制值域
        Integer sexLimit = dto.getSexLimit() == null ? 3 : dto.getSexLimit();
        if (sexLimit != 1 && sexLimit != 2 && sexLimit != 3) {
            throw new BizException(BizCode.PARAM_ERROR, "性别限制不合法");
        }
        Integer maritalStatus = dto.getMaritalStatus() == null ? 0 : dto.getMaritalStatus();
        if (maritalStatus != 0 && maritalStatus != 1 && maritalStatus != 2) {
            throw new BizException(BizCode.PARAM_ERROR, "婚姻限制不合法");
        }
        Integer defaultFlag = normalizeBinary(dto.getDefaultFlag(), 0, "是否默认");
        Integer activeFlag = normalizeBinary(dto.getActiveFlag(), 1, "状态");
        Integer sort = dto.getSort() == null ? 0 : dto.getSort();
        String memo = trimToNull(dto.getMemo());
        if (memo != null && memo.length() > 200) {
            throw new BizException(BizCode.PARAM_ERROR, "备注不能超过200字");
        }

        // 规则 3-6：明细校验 + 引用主数据回填
        List<CheckSheetTemplateItem> itemEntities = buildItems(dto.getItems());

        // 规则 8：打印参数校验
        CheckSheetPrintConfig configEntity = buildPrintConfig(dto.getPrintConfig());

        // ---------- 2 主表 ----------
        LocalDateTime now = LocalDateTime.now();
        String operator = currentUsername();
        if (id == null) {
            id = idWorker.nextId();
            CheckSheetTemplate t = new CheckSheetTemplate();
            t.setCheckSheetTemplateId(id);
            t.setTemplateCode(code);
            t.setTemplateName(name);
            t.setAlphabet(existing == null ? null : existing.getAlphabet());
            t.setHospitalId(hospitalId);
            t.setHospitalName(resolveHospitalName(hospitalId));
            t.setExaminationCategory(category);
            t.setExaminationCategoryName(CheckSheetDict.categoryName(category));
            t.setSexLimit(sexLimit);
            t.setSexLimitName(CheckSheetDict.sexLimitName(sexLimit));
            t.setMaritalStatus(maritalStatus);
            t.setMaritalStatusName(CheckSheetDict.maritalStatusName(maritalStatus));
            t.setDefaultFlag(defaultFlag);
            t.setDefaultFlagName(CheckSheetDict.yesNoName(defaultFlag));
            t.setActiveFlag(activeFlag);
            t.setActiveFlagName(CheckSheetDict.activeName(activeFlag));
            t.setSort(sort);
            t.setMemo(memo);
            t.setCreateTime(now);
            t.setUpdateTime(now);
            t.setCreateBy(operator);
            t.setUpdateBy(operator);
            templateMapper.insert(t);
        } else {
            LambdaUpdateWrapper<CheckSheetTemplate> uw = new LambdaUpdateWrapper<>();
            uw.eq(CheckSheetTemplate::getCheckSheetTemplateId, id)
                    .set(CheckSheetTemplate::getTemplateCode, code)
                    .set(CheckSheetTemplate::getTemplateName, name)
                    .set(CheckSheetTemplate::getHospitalId, hospitalId)
                    .set(CheckSheetTemplate::getHospitalName, resolveHospitalName(hospitalId))
                    .set(CheckSheetTemplate::getExaminationCategory, category)
                    .set(CheckSheetTemplate::getExaminationCategoryName, CheckSheetDict.categoryName(category))
                    .set(CheckSheetTemplate::getSexLimit, sexLimit)
                    .set(CheckSheetTemplate::getSexLimitName, CheckSheetDict.sexLimitName(sexLimit))
                    .set(CheckSheetTemplate::getMaritalStatus, maritalStatus)
                    .set(CheckSheetTemplate::getMaritalStatusName, CheckSheetDict.maritalStatusName(maritalStatus))
                    .set(CheckSheetTemplate::getDefaultFlag, defaultFlag)
                    .set(CheckSheetTemplate::getDefaultFlagName, CheckSheetDict.yesNoName(defaultFlag))
                    .set(CheckSheetTemplate::getActiveFlag, activeFlag)
                    .set(CheckSheetTemplate::getActiveFlagName, CheckSheetDict.activeName(activeFlag))
                    .set(CheckSheetTemplate::getSort, sort)
                    .set(CheckSheetTemplate::getMemo, memo)
                    .set(CheckSheetTemplate::getUpdateTime, now)
                    .set(CheckSheetTemplate::getUpdateBy, operator);
            templateMapper.update(null, uw);
        }

        // ---------- 3 默认模板互斥 ----------
        if (defaultFlag == 1) {
            templateMapper.clearDefaultOthers(id, hospitalId == null ? "" : hospitalId,
                    category == null ? -1 : category);
        }

        // ---------- 4 明细全量替换（按提交顺序重排 sort = i * 10） ----------
        itemMapper.delete(new LambdaQueryWrapper<CheckSheetTemplateItem>()
                .eq(CheckSheetTemplateItem::getCheckSheetTemplateId, id));
        int seq = 0;
        for (CheckSheetTemplateItem e : itemEntities) {
            seq += 10;
            e.setItemId(idWorker.nextId());
            e.setCheckSheetTemplateId(id);
            e.setSort(seq);
            e.setCreateTime(now);
            e.setUpdateTime(now);
            itemMapper.insert(e);
        }

        // ---------- 5 打印参数 upsert ----------
        upsertPrintConfig(id, configEntity, now);

        // ---------- 6 审计 + 缓存失效 ----------
        audit("save", id, code, (existing == null ? "新建" : "修改") + "检查单模板：" + name);
        evictCache(id);
        return str(id);
    }

    private LambdaQueryWrapper<CheckSheetTemplate> duplicateNameWrapper(String name, String hospitalId,
                                                                        Integer category, Long excludeId) {
        LambdaQueryWrapper<CheckSheetTemplate> w = new LambdaQueryWrapper<>();
        w.eq(CheckSheetTemplate::getTemplateName, name);
        if (hospitalId == null) {
            w.and(q -> q.isNull(CheckSheetTemplate::getHospitalId).or().eq(CheckSheetTemplate::getHospitalId, ""));
        } else {
            w.eq(CheckSheetTemplate::getHospitalId, hospitalId);
        }
        if (category == null) {
            w.isNull(CheckSheetTemplate::getExaminationCategory);
        } else {
            w.eq(CheckSheetTemplate::getExaminationCategory, category);
        }
        if (excludeId != null) {
            w.ne(CheckSheetTemplate::getCheckSheetTemplateId, excludeId);
        }
        return w;
    }

    /** 校验并构建明细实体（不含 itemId / templateId / sort，由保存流程统一赋值）。 */
    private List<CheckSheetTemplateItem> buildItems(List<CheckSheetTemplateItemDTO> items) {
        if (items == null || items.isEmpty()) {
            throw new BizException(BizCode.PARAM_ERROR, "检查单至少包含 1 个打印行");
        }
        Set<String> seenRefs = new HashSet<>();
        List<CheckSheetTemplateItem> list = new ArrayList<>(items.size());
        for (int idx = 0; idx < items.size(); idx++) {
            int rowNo = idx + 1;
            CheckSheetTemplateItemDTO d = items.get(idx);
            if (d == null) {
                throw new BizException(BizCode.PARAM_ERROR, "第" + rowNo + "行明细不能为空");
            }
            Integer type = d.getItemType();
            if (type == null || type < CheckSheetDict.ITEM_TYPE_COMBO || type > CheckSheetDict.ITEM_TYPE_TEXT) {
                throw new BizException(BizCode.PARAM_ERROR, "第" + rowNo + "行明细类型不合法");
            }
            String displayName = trim(d.getDisplayName());
            if (displayName.length() > 100) {
                throw new BizException(BizCode.PARAM_ERROR, "第" + rowNo + "行显示名不能超过100字");
            }
            int printFlag = normalizeBinary(d.getPrintFlag(), 1, "是否打印");
            int newPageFlag = normalizeBinary(d.getNewPageFlag(), 0, "是否另起一页");

            CheckSheetTemplateItem e = new CheckSheetTemplateItem();
            e.setItemType(type);
            e.setItemTypeName(CheckSheetDict.itemTypeName(type));
            e.setPrintFlag(printFlag);
            e.setPrintFlagName(CheckSheetDict.yesNoName(printFlag));
            e.setNewPageFlag(newPageFlag);
            e.setNewPageFlagName(CheckSheetDict.yesNoName(newPageFlag));

            if (type == CheckSheetDict.ITEM_TYPE_COMBO || type == CheckSheetDict.ITEM_TYPE_EXAM) {
                String refId = trim(d.getRefId());
                if (refId.isEmpty()) {
                    throw new BizException(BizCode.PARAM_ERROR, type == CheckSheetDict.ITEM_TYPE_COMBO
                            ? "引用的组合项目不存在或已停用" : "引用的体检项目不存在或已停用");
                }
                if (!seenRefs.add(type + ":" + refId)) {
                    throw new BizException(BizCode.PARAM_ERROR, "存在重复项目");
                }
                Map<String, Object> ref = type == CheckSheetDict.ITEM_TYPE_COMBO
                        ? findCombo(refId) : findExamItem(refId);
                if (ref == null) {
                    throw new BizException(BizCode.PARAM_ERROR, type == CheckSheetDict.ITEM_TYPE_COMBO
                            ? "引用的组合项目不存在或已停用" : "引用的体检项目不存在或已停用");
                }
                e.setRefId(refId);
                e.setRefCode(strOrNull(ref.get("code")));
                e.setRefName(strOrNull(ref.get("name")));
                e.setHospitalDepartmentId(strOrNull(ref.get("deptId")));
                e.setHospitalDepartmentName(strOrNull(ref.get("deptName")));
                e.setDisplayName(displayName.isEmpty() ? null : displayName);
            } else if (type == CheckSheetDict.ITEM_TYPE_GROUP) {
                String title = trim(d.getGroupTitle());
                if (title.isEmpty()) {
                    title = displayName;
                }
                if (title.isEmpty()) {
                    throw new BizException(BizCode.PARAM_ERROR, "第" + rowNo + "行分组标题不能为空");
                }
                if (title.length() > 100) {
                    throw new BizException(BizCode.PARAM_ERROR, "第" + rowNo + "行分组标题不能超过100字");
                }
                e.setGroupTitle(title);
                e.setRefName(title);
                e.setDisplayName(displayName.isEmpty() ? null : displayName);
            } else {
                String text = displayName.isEmpty() ? trim(d.getGroupTitle()) : displayName;
                if (text.isEmpty()) {
                    throw new BizException(BizCode.PARAM_ERROR, "第" + rowNo + "行固定文本不能为空");
                }
                if (text.length() > 100) {
                    throw new BizException(BizCode.PARAM_ERROR, "第" + rowNo + "行固定文本不能超过100字");
                }
                e.setDisplayName(text);
            }
            list.add(e);
        }
        return list;
    }

    /** 校验并构建打印参数实体（缺省值符合 2.4）。 */
    private CheckSheetPrintConfig buildPrintConfig(CheckSheetPrintConfigDTO dto) {
        CheckSheetPrintConfigDTO c = dto == null ? new CheckSheetPrintConfigDTO() : dto;
        CheckSheetPrintConfig e = new CheckSheetPrintConfig();

        String paper = trim(c.getPaperSize());
        if (paper.isEmpty()) {
            paper = "A4";
        }
        if (!CheckSheetDict.PAPER_SIZES.contains(paper)) {
            throw new BizException(BizCode.PARAM_ERROR, "纸张规格不合法");
        }
        e.setPaperSize(paper);

        int orientation = c.getOrientation() == null ? 1 : c.getOrientation();
        if (orientation != 1 && orientation != 2) {
            throw new BizException(BizCode.PARAM_ERROR, "纸张方向不合法");
        }
        e.setOrientation(orientation);
        e.setOrientationName(CheckSheetDict.orientationName(orientation));

        e.setMarginTop(checkMargin(c.getMarginTop(), "上边距"));
        e.setMarginBottom(checkMargin(c.getMarginBottom(), "下边距"));
        e.setMarginLeft(checkMargin(c.getMarginLeft(), "左边距"));
        e.setMarginRight(checkMargin(c.getMarginRight(), "右边距"));

        int titleFont = c.getTitleFontSize() == null ? 16 : c.getTitleFontSize();
        if (titleFont < 10 || titleFont > 24) {
            throw new BizException(BizCode.PARAM_ERROR, "标题字号范围为 10-24 pt");
        }
        e.setTitleFontSize(titleFont);

        int bodyFont = c.getBodyFontSize() == null ? 10 : c.getBodyFontSize();
        if (bodyFont < 8 || bodyFont > 14) {
            throw new BizException(BizCode.PARAM_ERROR, "正文字号范围为 8-14 pt");
        }
        e.setBodyFontSize(bodyFont);

        String header = trimToNull(c.getHeaderText());
        if (header != null && header.length() > 200) {
            throw new BizException(BizCode.PARAM_ERROR, "页眉文本不能超过200字");
        }
        e.setHeaderText(header);
        String footer = trimToNull(c.getFooterText());
        if (footer != null && footer.length() > 200) {
            throw new BizException(BizCode.PARAM_ERROR, "页脚文本不能超过200字");
        }
        e.setFooterText(footer);

        e.setShowLogoFlag(normalizeBinary(c.getShowLogoFlag(), 1, "打印院徽"));
        e.setShowBarcodeFlag(normalizeBinary(c.getShowBarcodeFlag(), 1, "打印条码"));
        e.setShowQrFlag(normalizeBinary(c.getShowQrFlag(), 0, "打印二维码"));

        int copies = c.getPrintCopies() == null ? 1 : c.getPrintCopies();
        if (copies < 1 || copies > 5) {
            throw new BizException(BizCode.PARAM_ERROR, "打印份数范围为 1-5");
        }
        e.setPrintCopies(copies);

        int duplex = normalizeBinary(c.getDuplexFlag(), 0, "双面打印");
        e.setDuplexFlag(duplex);
        e.setDuplexFlagName(CheckSheetDict.yesNoName(duplex));
        return e;
    }

    private BigDecimal checkMargin(BigDecimal value, String label) {
        BigDecimal v = value == null ? DEFAULT_MARGIN : value;
        if (v.compareTo(MIN_MARGIN) < 0 || v.compareTo(MAX_MARGIN) > 0) {
            throw new BizException(BizCode.PARAM_ERROR, label + "范围为 0-50 mm");
        }
        return v.setScale(1, RoundingMode.HALF_UP);
    }

    private void upsertPrintConfig(Long templateId, CheckSheetPrintConfig src, LocalDateTime now) {
        CheckSheetPrintConfig old = printConfigMapper.selectOne(new LambdaQueryWrapper<CheckSheetPrintConfig>()
                .eq(CheckSheetPrintConfig::getCheckSheetTemplateId, templateId)
                .last("LIMIT 1"));
        if (old == null) {
            src.setConfigId(idWorker.nextId());
            src.setCheckSheetTemplateId(templateId);
            src.setCreateTime(now);
            src.setUpdateTime(now);
            printConfigMapper.insert(src);
        } else {
            src.setConfigId(old.getConfigId());
            src.setCheckSheetTemplateId(templateId);
            LambdaUpdateWrapper<CheckSheetPrintConfig> uw = new LambdaUpdateWrapper<>();
            uw.eq(CheckSheetPrintConfig::getConfigId, old.getConfigId())
                    .set(CheckSheetPrintConfig::getPaperSize, src.getPaperSize())
                    .set(CheckSheetPrintConfig::getOrientation, src.getOrientation())
                    .set(CheckSheetPrintConfig::getOrientationName, src.getOrientationName())
                    .set(CheckSheetPrintConfig::getMarginTop, src.getMarginTop())
                    .set(CheckSheetPrintConfig::getMarginBottom, src.getMarginBottom())
                    .set(CheckSheetPrintConfig::getMarginLeft, src.getMarginLeft())
                    .set(CheckSheetPrintConfig::getMarginRight, src.getMarginRight())
                    .set(CheckSheetPrintConfig::getTitleFontSize, src.getTitleFontSize())
                    .set(CheckSheetPrintConfig::getBodyFontSize, src.getBodyFontSize())
                    .set(CheckSheetPrintConfig::getHeaderText, src.getHeaderText())
                    .set(CheckSheetPrintConfig::getFooterText, src.getFooterText())
                    .set(CheckSheetPrintConfig::getShowLogoFlag, src.getShowLogoFlag())
                    .set(CheckSheetPrintConfig::getShowBarcodeFlag, src.getShowBarcodeFlag())
                    .set(CheckSheetPrintConfig::getShowQrFlag, src.getShowQrFlag())
                    .set(CheckSheetPrintConfig::getPrintCopies, src.getPrintCopies())
                    .set(CheckSheetPrintConfig::getDuplexFlag, src.getDuplexFlag())
                    .set(CheckSheetPrintConfig::getDuplexFlagName, src.getDuplexFlagName())
                    .set(CheckSheetPrintConfig::getUpdateTime, now);
            printConfigMapper.update(null, uw);
        }
    }

    // ================================================================== 删除 / 复制 / 默认 / 启停

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(String id) {
        Long templateId = requireId(id);
        CheckSheetTemplate t = templateMapper.selectById(templateId);
        if (t == null) {
            throw new BizException(BizCode.PARAM_NOT_FOUND, "模板不存在");
        }
        long refs = countReferences(templateId);
        if (refs > 0) {
            throw new BizException(BizCode.CONFLICT, "该模板已被登记单引用，请改为停用");
        }
        itemMapper.delete(new LambdaQueryWrapper<CheckSheetTemplateItem>()
                .eq(CheckSheetTemplateItem::getCheckSheetTemplateId, templateId));
        printConfigMapper.delete(new LambdaQueryWrapper<CheckSheetPrintConfig>()
                .eq(CheckSheetPrintConfig::getCheckSheetTemplateId, templateId));
        templateMapper.deleteById(templateId);
        audit("delete", templateId, t.getTemplateCode(), "删除检查单模板：" + t.getTemplateName());
        evictCache(templateId);
    }

    /**
     * 统计引用该模板的登记单 / 打印记录数量。
     * 自动探测库内除三张检查单表外所有含 check_sheet_template_id 列的表，便于后续登记单表接入。
     */
    private long countReferences(Long templateId) {
        try {
            List<String> tables = jdbc.queryForList(
                    "SELECT TABLE_NAME FROM information_schema.COLUMNS "
                            + "WHERE TABLE_SCHEMA = DATABASE() AND COLUMN_NAME = 'check_sheet_template_id' "
                            + "AND TABLE_NAME NOT IN ('pe_check_sheet_template','pe_check_sheet_template_item','pe_check_sheet_print_config')",
                    String.class);
            long total = 0L;
            for (String table : tables) {
                if (table == null || !table.matches("[A-Za-z0-9_]+")) {
                    continue;
                }
                Long n = jdbc.queryForObject("SELECT COUNT(1) FROM `" + table
                        + "` WHERE check_sheet_template_id = ?", Long.class, templateId);
                total += n == null ? 0L : n;
            }
            return total;
        } catch (Exception e) {
            log.warn("[CHECK-SHEET] 引用检查失败，按无引用处理: {}", e.getMessage());
            return 0L;
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String copy(CheckSheetCopyDTO dto) {
        if (dto == null) {
            throw new BizException(BizCode.PARAM_ERROR, "复制参数不能为空");
        }
        CheckSheetTemplateVO source = detail(dto.getCheckSheetTemplateId());
        String name = trim(dto.getTemplateName());
        if (name.isEmpty()) {
            name = source.getTemplateName() + "（副本）";
        }
        if (name.length() > 100) {
            throw new BizException(BizCode.PARAM_ERROR, "模板名称不能超过100字");
        }
        Long dup = templateMapper.selectCount(duplicateNameWrapper(name, source.getHospitalId(),
                source.getExaminationCategory(), null));
        if (dup != null && dup > 0) {
            throw new BizException(BizCode.PARAM_ERROR, "模板名称已存在");
        }
        Long newId = idWorker.nextId();
        String newCode = generateCode();
        LocalDateTime now = LocalDateTime.now();
        String operator = currentUsername();

        CheckSheetTemplate t = new CheckSheetTemplate();
        t.setCheckSheetTemplateId(newId);
        t.setTemplateCode(newCode);
        t.setTemplateName(name);
        t.setAlphabet(source.getAlphabet());
        t.setHospitalId(source.getHospitalId());
        t.setHospitalName(source.getHospitalName());
        t.setExaminationCategory(source.getExaminationCategory());
        t.setExaminationCategoryName(source.getExaminationCategoryName());
        t.setSexLimit(source.getSexLimit());
        t.setSexLimitName(source.getSexLimitName());
        t.setMaritalStatus(source.getMaritalStatus());
        t.setMaritalStatusName(source.getMaritalStatusName());
        // 复制出的模板不继承默认标记，避免同院区同类别出现两个默认
        t.setDefaultFlag(0);
        t.setDefaultFlagName(CheckSheetDict.yesNoName(0));
        t.setActiveFlag(1);
        t.setActiveFlagName(CheckSheetDict.activeName(1));
        t.setSort(source.getSort());
        t.setMemo(source.getMemo());
        t.setCreateTime(now);
        t.setUpdateTime(now);
        t.setCreateBy(operator);
        t.setUpdateBy(operator);
        templateMapper.insert(t);

        int seq = 0;
        for (CheckSheetTemplateItemVO s : source.getItems()) {
            seq += 10;
            CheckSheetTemplateItem e = new CheckSheetTemplateItem();
            e.setItemId(idWorker.nextId());
            e.setCheckSheetTemplateId(newId);
            e.setItemType(s.getItemType());
            e.setItemTypeName(s.getItemTypeName());
            e.setRefId(s.getRefId());
            e.setRefCode(s.getRefCode());
            e.setRefName(s.getRefName());
            e.setHospitalDepartmentId(s.getHospitalDepartmentId());
            e.setHospitalDepartmentName(s.getHospitalDepartmentName());
            e.setGroupTitle(s.getGroupTitle());
            e.setDisplayName(s.getDisplayName());
            e.setSort(seq);
            e.setPrintFlag(s.getPrintFlag() == null ? 1 : s.getPrintFlag());
            e.setPrintFlagName(CheckSheetDict.yesNoName(e.getPrintFlag()));
            e.setNewPageFlag(s.getNewPageFlag() == null ? 0 : s.getNewPageFlag());
            e.setNewPageFlagName(CheckSheetDict.yesNoName(e.getNewPageFlag()));
            e.setCreateTime(now);
            e.setUpdateTime(now);
            itemMapper.insert(e);
        }

        CheckSheetPrintConfig cfg = new CheckSheetPrintConfig();
        CheckSheetPrintConfigVO sc = source.getPrintConfig();
        if (sc != null) {
            cfg.setPaperSize(sc.getPaperSize());
            cfg.setOrientation(sc.getOrientation());
            cfg.setOrientationName(sc.getOrientationName());
            cfg.setMarginTop(sc.getMarginTop());
            cfg.setMarginBottom(sc.getMarginBottom());
            cfg.setMarginLeft(sc.getMarginLeft());
            cfg.setMarginRight(sc.getMarginRight());
            cfg.setTitleFontSize(sc.getTitleFontSize());
            cfg.setBodyFontSize(sc.getBodyFontSize());
            cfg.setHeaderText(sc.getHeaderText());
            cfg.setFooterText(sc.getFooterText());
            cfg.setShowLogoFlag(sc.getShowLogoFlag());
            cfg.setShowBarcodeFlag(sc.getShowBarcodeFlag());
            cfg.setShowQrFlag(sc.getShowQrFlag());
            cfg.setPrintCopies(sc.getPrintCopies());
            cfg.setDuplexFlag(sc.getDuplexFlag());
            cfg.setDuplexFlagName(sc.getDuplexFlagName());
        } else {
            CheckSheetPrintConfig defaults = buildPrintConfig(null);
            cfg = defaults;
        }
        cfg.setConfigId(idWorker.nextId());
        cfg.setCheckSheetTemplateId(newId);
        cfg.setCreateTime(now);
        cfg.setUpdateTime(now);
        printConfigMapper.insert(cfg);

        audit("copy", newId, newCode, "复制检查单模板：" + source.getTemplateCode() + " -> " + newCode + "（" + name + "）");
        evictCache(newId);
        return str(newId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void setDefault(CheckSheetDefaultDTO dto) {
        if (dto == null) {
            throw new BizException(BizCode.PARAM_ERROR, "参数不能为空");
        }
        Long id = requireId(dto.getCheckSheetTemplateId());
        CheckSheetTemplate t = templateMapper.selectById(id);
        if (t == null) {
            throw new BizException(BizCode.PARAM_NOT_FOUND, "模板不存在");
        }
        // /default 接口语义为「设为默认」，未显式传 defaultFlag 时按 1 处理；传 0 表示取消默认
        int flag = normalizeBinary(dto.getDefaultFlag(), 1, "是否默认");
        LambdaUpdateWrapper<CheckSheetTemplate> uw = new LambdaUpdateWrapper<>();
        uw.eq(CheckSheetTemplate::getCheckSheetTemplateId, id)
                .set(CheckSheetTemplate::getDefaultFlag, flag)
                .set(CheckSheetTemplate::getDefaultFlagName, CheckSheetDict.yesNoName(flag))
                .set(CheckSheetTemplate::getUpdateTime, LocalDateTime.now())
                .set(CheckSheetTemplate::getUpdateBy, currentUsername());
        templateMapper.update(null, uw);
        if (flag == 1) {
            templateMapper.clearDefaultOthers(id, t.getHospitalId() == null ? "" : t.getHospitalId(),
                    t.getExaminationCategory() == null ? -1 : t.getExaminationCategory());
        }
        audit("setDefault", id, t.getTemplateCode(), (flag == 1 ? "设为默认" : "取消默认") + "检查单模板：" + t.getTemplateName());
        evictCache(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void setActive(CheckSheetActiveDTO dto) {
        if (dto == null) {
            throw new BizException(BizCode.PARAM_ERROR, "参数不能为空");
        }
        Long id = requireId(dto.getCheckSheetTemplateId());
        CheckSheetTemplate t = templateMapper.selectById(id);
        if (t == null) {
            throw new BizException(BizCode.PARAM_NOT_FOUND, "模板不存在");
        }
        int flag = normalizeBinary(dto.getActiveFlag(), 1, "状态");
        LambdaUpdateWrapper<CheckSheetTemplate> uw = new LambdaUpdateWrapper<>();
        uw.eq(CheckSheetTemplate::getCheckSheetTemplateId, id)
                .set(CheckSheetTemplate::getActiveFlag, flag)
                .set(CheckSheetTemplate::getActiveFlagName, CheckSheetDict.activeName(flag))
                .set(CheckSheetTemplate::getUpdateTime, LocalDateTime.now())
                .set(CheckSheetTemplate::getUpdateBy, currentUsername());
        templateMapper.update(null, uw);
        audit("setActive", id, t.getTemplateCode(), (flag == 1 ? "启用" : "停用") + "检查单模板：" + t.getTemplateName());
        evictCache(id);
    }

    // ================================================================== 打印渲染 / 默认模板

    @Override
    public CheckSheetRenderVO render(String id, String personId) {
        CheckSheetTemplateVO vo = detail(id);
        CheckSheetRenderVO out = new CheckSheetRenderVO();
        out.setTemplate(vo);
        out.setPrintConfig(vo.getPrintConfig());
        out.setPerson(loadPerson(personId));

        List<Map<String, Object>> rows = new ArrayList<>();
        for (CheckSheetTemplateItemVO it : vo.getItems()) {
            if (it.getPrintFlag() == null || it.getPrintFlag() != 1) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("itemId", it.getItemId());
            row.put("itemType", it.getItemType());
            row.put("itemTypeName", it.getItemTypeName());
            row.put("refId", it.getRefId());
            row.put("refCode", it.getRefCode());
            row.put("refName", it.getRefName());
            row.put("groupTitle", it.getGroupTitle());
            row.put("deptName", it.getHospitalDepartmentName());
            row.put("displayName", firstNonBlank(it.getDisplayName(), it.getRefName(), it.getGroupTitle()));
            row.put("newPageFlag", it.getNewPageFlag());
            row.put("sort", it.getSort());
            rows.add(row);
        }
        out.setRows(rows);
        out.setPages(paginate(rows, vo.getPrintConfig()));
        out.setTotalPages(out.getPages().size());
        return out;
    }

    /** 按纸张可用高度与另起页标记分页；行高与可用高度按 bodyFontSize 折算。 */
    private List<List<Map<String, Object>>> paginate(List<Map<String, Object>> rows, CheckSheetPrintConfigVO cfg) {
        List<List<Map<String, Object>>> pages = new ArrayList<>();
        if (rows.isEmpty()) {
            return pages;
        }
        String paper = cfg == null ? "A4" : cfg.getPaperSize();
        int orientation = cfg == null || cfg.getOrientation() == null ? 1 : cfg.getOrientation();
        double[] mm = paperSizeMm(paper);
        double pageHeight = orientation == 2 ? mm[0] : mm[1];
        double marginTop = cfg == null || cfg.getMarginTop() == null ? 15 : cfg.getMarginTop().doubleValue();
        double marginBottom = cfg == null || cfg.getMarginBottom() == null ? 15 : cfg.getMarginBottom().doubleValue();
        int bodyFont = cfg == null || cfg.getBodyFontSize() == null ? 10 : cfg.getBodyFontSize();
        int titleFont = cfg == null || cfg.getTitleFontSize() == null ? 16 : cfg.getTitleFontSize();

        double usable = Math.max(pageHeight - marginTop - marginBottom, 20);
        // 1pt = 0.3528mm；正文行高按 1.8 倍字号折算
        double lineMm = bodyFont * 0.3528 * 1.8;
        // 顶部固定区（院徽/页眉/标题/人员信息/条码）与页脚预留
        double fixedMm = 30 + titleFont * 0.3528 * 2;
        int capacity = (int) Math.floor(Math.max(usable - fixedMm, lineMm) / lineMm);
        capacity = Math.max(capacity, 5);

        List<Map<String, Object>> current = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            boolean pageBreak = Integer.valueOf(1).equals(row.get("newPageFlag"));
            if (!current.isEmpty() && (pageBreak || current.size() >= capacity)) {
                pages.add(current);
                current = new ArrayList<>();
            }
            current.add(row);
        }
        if (!current.isEmpty()) {
            pages.add(current);
        }
        return pages;
    }

    private Map<String, Object> loadPerson(String personId) {
        Map<String, Object> person = new LinkedHashMap<>();
        if (!notBlank(personId)) {
            person.put("personId", "");
            person.put("peNo", "TJ202612150001");
            person.put("name", "张三");
            person.put("sex", "男");
            person.put("age", 36);
            person.put("workUnit", "示例单位");
            person.put("registerDate", LocalDateTime.now().toLocalDate().toString());
            return person;
        }
        if (!isNumeric(personId.trim())) {
            throw new BizException(BizCode.PARAM_NOT_FOUND, "人员不存在");
        }
        try {
            List<Map<String, Object>> rs = jdbc.queryForList(
                    "SELECT person_id, pe_no, name, sex_flag, age, work_unit, register_date FROM pe_person WHERE person_id = ? LIMIT 1",
                    Long.valueOf(personId.trim()));
            if (rs.isEmpty()) {
                throw new BizException(BizCode.PARAM_NOT_FOUND, "人员不存在");
            }
            Map<String, Object> r = rs.get(0);
            person.put("personId", str(r.get("person_id")));
            person.put("peNo", str(r.get("pe_no")));
            person.put("name", str(r.get("name")));
            person.put("sex", "1".equals(str(r.get("sex_flag"))) ? "男" : ("2".equals(str(r.get("sex_flag"))) ? "女" : ""));
            person.put("age", r.get("age"));
            person.put("workUnit", str(r.get("work_unit")));
            person.put("registerDate", r.get("register_date") == null ? "" : String.valueOf(r.get("register_date")));
            return person;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("[CHECK-SHEET] 人员信息查询失败: {}", e.getMessage());
            person.put("personId", personId);
            return person;
        }
    }

    @Override
    public CheckSheetTemplateVO defaultTemplate(String hospitalId, Integer category, Integer sexLimit, Integer maritalStatus) {
        String key = DEFAULT_CACHE_PREFIX + (hospitalId == null ? "" : hospitalId) + ":"
                + (category == null ? "" : category) + ":"
                + (sexLimit == null ? "" : sexLimit) + ":"
                + (maritalStatus == null ? "" : maritalStatus);
        try {
            String json = redisTemplate.opsForValue().get(key);
            if (json != null && !json.isEmpty()) {
                return objectMapper.readValue(json, CheckSheetTemplateVO.class);
            }
        } catch (Exception e) {
            log.debug("[CHECK-SHEET] 默认模板缓存读取失败，回退数据库: {}", e.getMessage());
        }
        LambdaQueryWrapper<CheckSheetTemplate> w = new LambdaQueryWrapper<>();
        w.eq(CheckSheetTemplate::getActiveFlag, 1);
        if (notBlank(hospitalId)) {
            w.and(q -> q.isNull(CheckSheetTemplate::getHospitalId)
                    .or().eq(CheckSheetTemplate::getHospitalId, "")
                    .or().eq(CheckSheetTemplate::getHospitalId, hospitalId));
        }
        if (category != null) {
            w.and(q -> q.isNull(CheckSheetTemplate::getExaminationCategory)
                    .or().eq(CheckSheetTemplate::getExaminationCategory, category));
        }
        int sex = sexLimit == null ? 3 : sexLimit;
        w.and(q -> q.eq(CheckSheetTemplate::getSexLimit, 3).or().eq(CheckSheetTemplate::getSexLimit, sex));
        int marital = maritalStatus == null ? 0 : maritalStatus;
        w.and(q -> q.isNull(CheckSheetTemplate::getMaritalStatus)
                .or().eq(CheckSheetTemplate::getMaritalStatus, marital));
        w.orderByDesc(CheckSheetTemplate::getDefaultFlag)
                .orderByAsc(CheckSheetTemplate::getSort)
                .orderByDesc(CheckSheetTemplate::getCreateTime)
                .last("LIMIT 1");
        CheckSheetTemplate t = templateMapper.selectOne(w);
        if (t == null) {
            return null;
        }
        CheckSheetTemplateVO vo = detail(str(t.getCheckSheetTemplateId()));
        try {
            redisTemplate.opsForValue().set(key, objectMapper.writeValueAsString(vo),
                    TEMPLATE_CACHE_MINUTES, TimeUnit.MINUTES);
        } catch (Exception e) {
            log.debug("[CHECK-SHEET] 默认模板缓存写入失败: {}", e.getMessage());
        }
        return vo;
    }

    // ================================================================== 主数据引用

    /** 查询组合项目主数据（pe_combo），要求启用；支持按自增ID或编码查询。 */
    private Map<String, Object> findCombo(String refId) {
        try {
            String sql = "SELECT combo_code, combo_name, exec_dept_id, exec_dept_name, status_flag "
                    + "FROM pe_combo WHERE " + (isNumeric(refId) ? "id = ?" : "combo_code = ?") + " LIMIT 1";
            Object arg = isNumeric(refId) ? Long.valueOf(refId) : refId;
            List<Map<String, Object>> rs = jdbc.queryForList(sql, arg);
            if (rs.isEmpty()) {
                return null;
            }
            Map<String, Object> r = rs.get(0);
            if (intVal(r.get("status_flag"), 0) != 1) {
                return null;
            }
            Map<String, Object> out = new HashMap<>();
            out.put("code", r.get("combo_code"));
            out.put("name", r.get("combo_name"));
            out.put("deptId", r.get("exec_dept_id"));
            out.put("deptName", r.get("exec_dept_name"));
            return out;
        } catch (Exception e) {
            log.warn("[CHECK-SHEET] 组合项目查询失败 refId={}: {}", refId, e.getMessage());
            return null;
        }
    }

    /** 查询体检项目主数据（pe_exam_item），要求启用；支持按自增ID或编码查询。 */
    private Map<String, Object> findExamItem(String refId) {
        try {
            String sql = "SELECT item_code, item_name, dept_id, dept_name, status_flag "
                    + "FROM pe_exam_item WHERE " + (isNumeric(refId) ? "id = ?" : "item_code = ?") + " LIMIT 1";
            Object arg = isNumeric(refId) ? Long.valueOf(refId) : refId;
            List<Map<String, Object>> rs = jdbc.queryForList(sql, arg);
            if (rs.isEmpty()) {
                return null;
            }
            Map<String, Object> r = rs.get(0);
            if (intVal(r.get("status_flag"), 0) != 1) {
                return null;
            }
            Map<String, Object> out = new HashMap<>();
            out.put("code", r.get("item_code"));
            out.put("name", r.get("item_name"));
            out.put("deptId", r.get("dept_id"));
            out.put("deptName", r.get("dept_name"));
            return out;
        } catch (Exception e) {
            log.warn("[CHECK-SHEET] 体检项目查询失败 refId={}: {}", refId, e.getMessage());
            return null;
        }
    }

    private String resolveHospitalName(String hospitalId) {
        if (!notBlank(hospitalId)) {
            return null;
        }
        try {
            List<String> rs = jdbc.queryForList(
                    "SELECT campus_name FROM org_campus WHERE CAST(id AS CHAR) = ? LIMIT 1",
                    String.class, hospitalId.trim());
            return rs.isEmpty() ? null : rs.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    // ================================================================== 编码 / 缓存 / 审计 / 转换

    /** 生成 JCD + 6 位编码（复用全局 sys_code_seq，保证不重复）。 */
    private synchronized String generateCode() {
        for (int attempt = 0; attempt < 100; attempt++) {
            long n;
            try {
                KeyHolder kh = new GeneratedKeyHolder();
                jdbc.update(con -> con.prepareStatement("INSERT INTO sys_code_seq (created_at) VALUES (NOW())",
                        Statement.RETURN_GENERATED_KEYS), kh);
                Number key = kh.getKey();
                n = key == null ? System.currentTimeMillis() : key.longValue();
            } catch (Exception e) {
                n = System.nanoTime();
            }
            String code = "JCD" + String.format("%06d", Math.floorMod(n, 1_000_000L));
            Long c = templateMapper.selectCount(new LambdaQueryWrapper<CheckSheetTemplate>()
                    .eq(CheckSheetTemplate::getTemplateCode, code));
            if (c == null || c == 0) {
                return code;
            }
        }
        throw new IllegalStateException("模板编码生成失败");
    }

    private CheckSheetTemplateVO cacheGetTemplate(Long id) {
        try {
            String json = redisTemplate.opsForValue().get(TEMPLATE_CACHE_PREFIX + id);
            if (json == null || json.isEmpty()) {
                return null;
            }
            return objectMapper.readValue(json, CheckSheetTemplateVO.class);
        } catch (Exception e) {
            return null;
        }
    }

    private void cachePutTemplate(Long id, CheckSheetTemplateVO vo) {
        try {
            redisTemplate.opsForValue().set(TEMPLATE_CACHE_PREFIX + id, objectMapper.writeValueAsString(vo),
                    TEMPLATE_CACHE_MINUTES, TimeUnit.MINUTES);
        } catch (Exception e) {
            log.debug("[CHECK-SHEET] 模板缓存写入失败: {}", e.getMessage());
        }
    }

    private void evictCache(Long id) {
        try {
            // 默认模板互斥会改动同院区同类别其他模板的 default_flag，故按前缀整体清理详情缓存
            Set<String> templateKeys = redisTemplate.keys(TEMPLATE_CACHE_PREFIX + "*");
            if (templateKeys != null && !templateKeys.isEmpty()) {
                redisTemplate.delete(templateKeys);
            }
            Set<String> keys = redisTemplate.keys(DEFAULT_CACHE_PREFIX + "*");
            if (keys != null && !keys.isEmpty()) {
                redisTemplate.delete(keys);
            }
        } catch (Exception e) {
            log.debug("[CHECK-SHEET] 缓存清理失败: {}", e.getMessage());
        }
    }

    /** 写业务操作日志（保存 / 删除 / 设默认等），失败不影响主流程。 */
    private void audit(String action, Long templateId, String templateCode, String detail) {
        try {
            LoginUser user = LoginUserContext.get();
            AuditLog log = new AuditLog();
            log.setId(idWorker.nextId());
            log.setInstitutionId(user != null && user.getInstitutionId() != null ? user.getInstitutionId() : 0L);
            log.setUserId(user != null ? user.getUserId() : null);
            log.setUserName(currentUsername());
            log.setModule("checkSheet");
            log.setAction(action);
            log.setBizType("checkSheetTemplate");
            log.setBizId(str(templateId));
            Map<String, Object> param = new LinkedHashMap<>();
            param.put("templateCode", templateCode);
            param.put("detail", detail);
            log.setRequestParam(objectMapper.writeValueAsString(param));
            log.setResultCode("0");
            log.setCreatedAt(LocalDateTime.now());
            auditLogMapper.insert(log);
        } catch (Exception e) {
            log.warn("[CHECK-SHEET] 审计日志写入失败: {}", e.getMessage());
        }
    }

    private CheckSheetTemplateVO toTemplateVO(CheckSheetTemplate t, List<CheckSheetTemplateItem> items,
                                              CheckSheetPrintConfig cfg) {
        CheckSheetTemplateVO vo = new CheckSheetTemplateVO();
        vo.setCheckSheetTemplateId(str(t.getCheckSheetTemplateId()));
        vo.setTemplateCode(t.getTemplateCode());
        vo.setTemplateName(t.getTemplateName());
        vo.setAlphabet(t.getAlphabet());
        vo.setHospitalId(t.getHospitalId());
        vo.setHospitalName(t.getHospitalName());
        vo.setExaminationCategory(t.getExaminationCategory());
        vo.setExaminationCategoryName(t.getExaminationCategoryName());
        vo.setSexLimit(t.getSexLimit());
        vo.setSexLimitName(t.getSexLimitName());
        vo.setMaritalStatus(t.getMaritalStatus());
        vo.setMaritalStatusName(t.getMaritalStatusName());
        vo.setDefaultFlag(t.getDefaultFlag());
        vo.setDefaultFlagName(t.getDefaultFlagName());
        vo.setActiveFlag(t.getActiveFlag());
        vo.setActiveFlagName(t.getActiveFlagName());
        vo.setSort(t.getSort());
        vo.setMemo(t.getMemo());
        vo.setCreateTime(t.getCreateTime());
        vo.setUpdateTime(t.getUpdateTime());
        vo.setCreateBy(t.getCreateBy());
        vo.setUpdateBy(t.getUpdateBy());

        List<CheckSheetTemplateItemVO> itemVos = new ArrayList<>();
        if (items != null) {
            for (CheckSheetTemplateItem it : items) {
                CheckSheetTemplateItemVO iv = new CheckSheetTemplateItemVO();
                iv.setItemId(str(it.getItemId()));
                iv.setCheckSheetTemplateId(str(it.getCheckSheetTemplateId()));
                iv.setItemType(it.getItemType());
                iv.setItemTypeName(it.getItemTypeName() != null ? it.getItemTypeName()
                        : CheckSheetDict.itemTypeName(it.getItemType()));
                iv.setRefId(it.getRefId());
                iv.setRefCode(it.getRefCode());
                iv.setRefName(it.getRefName());
                iv.setHospitalDepartmentId(it.getHospitalDepartmentId());
                iv.setHospitalDepartmentName(it.getHospitalDepartmentName());
                iv.setGroupTitle(it.getGroupTitle());
                iv.setDisplayName(it.getDisplayName());
                iv.setSort(it.getSort());
                iv.setPrintFlag(it.getPrintFlag());
                iv.setPrintFlagName(it.getPrintFlagName() != null ? it.getPrintFlagName()
                        : CheckSheetDict.yesNoName(it.getPrintFlag()));
                iv.setNewPageFlag(it.getNewPageFlag());
                iv.setNewPageFlagName(it.getNewPageFlagName() != null ? it.getNewPageFlagName()
                        : CheckSheetDict.yesNoName(it.getNewPageFlag()));
                iv.setCreateTime(it.getCreateTime());
                iv.setUpdateTime(it.getUpdateTime());
                itemVos.add(iv);
            }
        }
        vo.setItems(itemVos);

        if (cfg != null) {
            CheckSheetPrintConfigVO cv = new CheckSheetPrintConfigVO();
            cv.setConfigId(str(cfg.getConfigId()));
            cv.setCheckSheetTemplateId(str(cfg.getCheckSheetTemplateId()));
            cv.setPaperSize(cfg.getPaperSize());
            cv.setOrientation(cfg.getOrientation());
            cv.setOrientationName(cfg.getOrientationName() != null ? cfg.getOrientationName()
                    : CheckSheetDict.orientationName(cfg.getOrientation()));
            cv.setMarginTop(cfg.getMarginTop());
            cv.setMarginBottom(cfg.getMarginBottom());
            cv.setMarginLeft(cfg.getMarginLeft());
            cv.setMarginRight(cfg.getMarginRight());
            cv.setTitleFontSize(cfg.getTitleFontSize());
            cv.setBodyFontSize(cfg.getBodyFontSize());
            cv.setHeaderText(cfg.getHeaderText());
            cv.setFooterText(cfg.getFooterText());
            cv.setShowLogoFlag(cfg.getShowLogoFlag());
            cv.setShowBarcodeFlag(cfg.getShowBarcodeFlag());
            cv.setShowQrFlag(cfg.getShowQrFlag());
            cv.setPrintCopies(cfg.getPrintCopies());
            cv.setDuplexFlag(cfg.getDuplexFlag());
            cv.setDuplexFlagName(cfg.getDuplexFlagName() != null ? cfg.getDuplexFlagName()
                    : CheckSheetDict.yesNoName(cfg.getDuplexFlag()));
            cv.setCreateTime(cfg.getCreateTime());
            cv.setUpdateTime(cfg.getUpdateTime());
            vo.setPrintConfig(cv);
        }
        return vo;
    }

    // ================================================================== 工具

    private static double[] paperSizeMm(String paperSize) {
        if ("A5".equalsIgnoreCase(paperSize)) {
            return new double[]{148, 210};
        }
        // A4 / A4-2 按 A4 尺寸处理
        return new double[]{210, 297};
    }

    private static Long parseId(String raw) {
        String v = trim(raw);
        if (v.isEmpty()) {
            return null;
        }
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            throw new BizException(BizCode.PARAM_ERROR, "模板ID不合法");
        }
    }

    private static Long requireId(String raw) {
        Long id = parseId(raw);
        if (id == null) {
            throw new BizException(BizCode.PARAM_ERROR, "模板ID不能为空");
        }
        return id;
    }

    private static int normalizeBinary(Integer value, int defaultValue, String label) {
        if (value == null) {
            return defaultValue;
        }
        if (value != 0 && value != 1) {
            throw new BizException(BizCode.PARAM_ERROR, label + "取值不合法");
        }
        return value;
    }

    private static String currentUsername() {
        LoginUser user = LoginUserContext.get();
        if (user == null) {
            return "system";
        }
        if (notBlank(user.getUsername())) {
            return user.getUsername();
        }
        return user.getUserId() == null ? "system" : String.valueOf(user.getUserId());
    }

    private static boolean notBlank(String v) {
        return v != null && !v.trim().isEmpty();
    }

    private static String trim(String v) {
        return v == null ? "" : v.trim();
    }

    private static String trimToNull(String v) {
        String t = trim(v);
        return t.isEmpty() ? null : t;
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static String strOrNull(Object v) {
        String s = str(v);
        return s.isEmpty() ? null : s;
    }

    private static int intVal(Object v, int defaultValue) {
        if (v == null) {
            return defaultValue;
        }
        if (v instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static boolean isNumeric(String v) {
        if (v == null || v.isEmpty()) {
            return false;
        }
        for (int i = 0; i < v.length(); i++) {
            if (!Character.isDigit(v.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static String firstNonBlank(String... values) {
        if (values != null) {
            for (String v : values) {
                if (v != null && !v.trim().isEmpty()) {
                    return v;
                }
            }
        }
        return "";
    }
}
