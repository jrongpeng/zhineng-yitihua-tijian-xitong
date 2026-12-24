package com.hms.service.checksheet;

import com.hms.service.checksheet.dto.CheckSheetActiveDTO;
import com.hms.service.checksheet.dto.CheckSheetCopyDTO;
import com.hms.service.checksheet.dto.CheckSheetDefaultDTO;
import com.hms.service.checksheet.dto.CheckSheetTemplateSaveDTO;
import com.hms.service.checksheet.vo.CheckSheetRenderVO;
import com.hms.service.checksheet.vo.CheckSheetTemplateVO;

import java.util.Map;

/**
 * 检查单模板服务。
 *
 * @author hms
 */
public interface CheckSheetTemplateService {

    /**
     * 分页查询模板列表（带明细数 itemCount）。
     *
     * @param current             页码，从 1 开始
     * @param size                每页条数
     * @param templateName        模板名称（模糊）
     * @param templateCode        模板编码（模糊）
     * @param hospitalId          院区ID
     * @param examinationCategory 体检类别
     * @param activeFlag          状态：1启用/0停用
     * @param defaultFlag         是否默认：1是/0否
     * @return records / total / current / size
     */
    Map<String, Object> page(int current, int size, String templateName, String templateCode,
                             String hospitalId, Integer examinationCategory, Integer activeFlag, Integer defaultFlag);

    /**
     * 模板详情（主表 + 明细 + 打印参数），带缓存。
     *
     * @param id 模板ID（字符串雪花ID）
     * @return 详情
     */
    CheckSheetTemplateVO detail(String id);

    /**
     * 保存模板（新建 / 更新同一入口，一次事务提交三层结构）。
     *
     * @param dto 保存入参
     * @return 模板ID（字符串）
     */
    String save(CheckSheetTemplateSaveDTO dto);

    /**
     * 删除模板（被登记单引用时抛出 409）。
     *
     * @param id 模板ID
     */
    void delete(String id);

    /**
     * 复制模板。
     *
     * @param dto 复制入参
     * @return 新模板ID（字符串）
     */
    String copy(CheckSheetCopyDTO dto);

    /**
     * 设为默认 / 取消默认（设为默认时同院区同体检类别其他模板自动取消默认）。
     *
     * @param dto 入参
     */
    void setDefault(CheckSheetDefaultDTO dto);

    /**
     * 启用 / 停用模板。
     *
     * @param dto 入参
     */
    void setActive(CheckSheetActiveDTO dto);

    /**
     * 组装打印渲染数据（含人员信息、过滤不打印行、按纸张与另起页标记分页）。
     *
     * @param id       模板ID
     * @param personId 受检人ID（可空，空则使用示例人员）
     * @return 渲染数据
     */
    CheckSheetRenderVO render(String id, String personId);

    /**
     * 按人员条件命中默认模板（结果缓存）。
     *
     * @param hospitalId      院区ID
     * @param category        体检类别
     * @param sexLimit        性别：1男/2女
     * @param maritalStatus   婚姻：0不限/1已婚/2未婚
     * @return 命中的模板详情，无命中返回 null
     */
    CheckSheetTemplateVO defaultTemplate(String hospitalId, Integer category, Integer sexLimit, Integer maritalStatus);
}
