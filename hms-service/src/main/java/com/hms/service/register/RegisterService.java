package com.hms.service.register;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.hms.common.core.BizCode;
import com.hms.common.enums.CheckinType;
import com.hms.common.enums.VisitStatus;
import com.hms.common.exception.BizException;
import com.hms.common.util.SnowflakeIdWorker;
import com.hms.dao.entity.*;
import com.hms.dao.mapper.*;
import com.hms.service.core.VisitNoGenerator;
import com.hms.service.register.dto.CheckInDTO;
import com.hms.service.register.vo.CheckInVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 到检登记服务：全流程单事务，复用/创建档案、生成体检号、展开套餐项目、生成条码、扣减号源。
 *
 * @author hms
 */
@Slf4j
@Service
public class RegisterService {

    private final CustArchiveMapper archiveMapper;
    private final ExamRegisterMapper registerMapper;
    private final ExamVisitMapper visitMapper;
    private final ExamOrderItemMapper orderItemMapper;
    private final ExamPackageMapper packageMapper;
    private final ExamPackageItemMapper packageItemMapper;
    private final ExamScheduleMapper scheduleMapper;
    private final ExamAppointmentMapper appointmentMapper;
    private final VisitNoGenerator visitNoGenerator;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();

    /**
     * 构造登记服务。
     */
    public RegisterService(CustArchiveMapper archiveMapper, ExamRegisterMapper registerMapper,
                           ExamVisitMapper visitMapper, ExamOrderItemMapper orderItemMapper,
                           ExamPackageMapper packageMapper, ExamPackageItemMapper packageItemMapper,
                           ExamScheduleMapper scheduleMapper, ExamAppointmentMapper appointmentMapper,
                           VisitNoGenerator visitNoGenerator) {
        this.archiveMapper = archiveMapper;
        this.registerMapper = registerMapper;
        this.visitMapper = visitMapper;
        this.orderItemMapper = orderItemMapper;
        this.packageMapper = packageMapper;
        this.packageItemMapper = packageItemMapper;
        this.scheduleMapper = scheduleMapper;
        this.appointmentMapper = appointmentMapper;
        this.visitNoGenerator = visitNoGenerator;
    }

    /**
     * 到检登记主流程。
     *
     * @param dto 登记请求
     * @return 导检单信息
     */
    @Transactional(rollbackFor = Exception.class)
    public CheckInVO checkIn(CheckInDTO dto) {
        // 1. 按身份证哈希查档案，存在复用，否则总院生成新档案号
        CustArchive archive = archiveMapper.selectOne(new LambdaQueryWrapper<CustArchive>()
                .eq(CustArchive::getInstitutionId, dto.getInstitutionId())
                .eq(CustArchive::getIdCardHash, dto.getIdCardHash())
                .eq(CustArchive::getIsDeleted, 0));
        if (archive == null) {
            archive = new CustArchive();
            archive.setId(idWorker.nextId());
            archive.setInstitutionId(dto.getInstitutionId());
            archive.setArchiveNo("DA" + String.format("%08d", Math.abs(dto.getIdCardHash().hashCode() % 100000000)));
            archive.setName(dto.getName());
            archive.setGender(dto.getGender());
            archive.setIdCardHash(dto.getIdCardHash());
            archive.setPhone(dto.getPhone());
            archive.setMergeStatus(0);
            archive.setCreatedBy(dto.getOperatorId());
            archive.setCreatedAt(LocalDateTime.now());
            archiveMapper.insert(archive);
        }

        // 2. 生成体检号
        String visitNo = visitNoGenerator.generate(archive.getArchiveNo(),
                dto.getCampusCode(), dto.getInstitutionId());

        // 3. 创建体检主表
        ExamPackage pkg = packageMapper.selectById(dto.getPackageId());
        if (pkg == null) {
            throw new BizException(BizCode.PARAM_NOT_FOUND, "套餐不存在");
        }
        ExamVisit visit = new ExamVisit();
        visit.setId(idWorker.nextId());
        visit.setInstitutionId(dto.getInstitutionId());
        visit.setCampusId(dto.getCampusId());
        visit.setCampusCode(dto.getCampusCode());
        visit.setVisitNo(visitNo);
        visit.setArchiveId(archive.getId());
        visit.setAppointmentId(dto.getAppointmentId());
        visit.setCompanyId(dto.getCompanyId());
        visit.setPackageId(pkg.getId());
        visit.setPackageName(pkg.getPackageName());
        visit.setVisitType(dto.getVisitType());
        visit.setVisitStatus(VisitStatus.REGISTERED.getCode());
        visit.setCheckinTime(LocalDateTime.now());
        visit.setPositiveCount(0);
        visit.setGiveUpCount(0);
        visit.setCreatedBy(dto.getOperatorId());
        visit.setCreatedAt(LocalDateTime.now());
        visitMapper.insert(visit);

        // 4. 展开套餐项目，生成条码
        List<ExamPackageItem> pkgItems = packageItemMapper.selectList(
                new LambdaQueryWrapper<ExamPackageItem>().eq(ExamPackageItem::getPackageId, pkg.getId()));
        List<ExamOrderItem> orderItems = new ArrayList<>();
        String date = LocalDateTime.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        int seq = 1;
        for (ExamPackageItem pi : pkgItems) {
            ExamOrderItem item = new ExamOrderItem();
            item.setId(idWorker.nextId());
            item.setInstitutionId(dto.getInstitutionId());
            item.setCampusId(dto.getCampusId());
            item.setVisitId(visit.getId());
            item.setItemId(pi.getItemId());
            item.setBarcodeNo(String.format("%d%s%06d", dto.getCampusCode(), date, seq++));
            item.setExecStatus(0);
            item.setCallCount(0);
            item.setCreatedAt(LocalDateTime.now());
            item.setUpdatedAt(LocalDateTime.now());
            orderItems.add(item);
        }
        if (!orderItems.isEmpty()) {
            orderItems.forEach(orderItemMapper::insert);
        }

        // 5. 登记记录 + 预约状态更新
        ExamRegister reg = new ExamRegister();
        reg.setId(idWorker.nextId());
        reg.setInstitutionId(dto.getInstitutionId());
        reg.setCampusId(dto.getCampusId());
        reg.setArchiveId(archive.getId());
        reg.setAppointmentId(dto.getAppointmentId());
        reg.setIdCardNo(dto.getIdCardHash());
        reg.setCheckinType(dto.getCheckinType() == null ? CheckinType.FRONT_DESK.getCode() : dto.getCheckinType());
        reg.setCheckinTime(LocalDateTime.now());
        reg.setOperatorId(dto.getOperatorId());
        registerMapper.insert(reg);

        if (dto.getAppointmentId() != null) {
            ExamAppointment appointment = new ExamAppointment();
            appointment.setId(dto.getAppointmentId());
            appointment.setAppointStatus(2);
            appointmentMapper.updateById(appointment);
        }

        // 6. 组装导检单
        CheckInVO vo = new CheckInVO();
        vo.setVisitId(visit.getId());
        vo.setVisitNo(visitNo);
        vo.setArchiveNo(archive.getArchiveNo());
        vo.setName(archive.getName());
        vo.setPackageName(pkg.getPackageName());
        vo.setBarcodeList(orderItems.stream().map(ExamOrderItem::getBarcodeNo).toList());
        vo.setAttention("请按导检单顺序前往各科室检查，空腹项目请于上午完成。");
        return vo;
    }
}
