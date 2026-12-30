package com.aitravel.modules.governance.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/** 审计链全量校验结果：断链、缺失、尾截断、链头不一致、外部锚点不一致分别报告。 */
@Data
public class AuditVerifyVO {

    private boolean ok;
    private long count;
    private long lastSeq;
    private String computedHeadHash;
    private String expectedHeadHash;
    private Head recordedHead;
    private List<Failure> failures = new ArrayList<>();

    @Data
    public static class Head {
        private Long lastSeq;
        private String lastHash;
        private Long recordCount;
    }

    @Data
    public static class Failure {
        private String type;
        private Long seq;
        private String detail;

        public Failure() {
        }

        public Failure(String type, Long seq, String detail) {
            this.type = type;
            this.seq = seq;
            this.detail = detail;
        }
    }
}
