package com.hms.service.register.vo;

import lombok.Data;

import java.util.List;

/**
 * 导检单返回对象。
 *
 * @author hms
 */
@Data
public class CheckInVO {

    private Long visitId;
    private String visitNo;
    private String archiveNo;
    private String name;
    private String packageName;
    private List<String> barcodeList;
    private String attention;
}
