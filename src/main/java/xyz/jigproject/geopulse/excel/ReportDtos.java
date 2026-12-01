package xyz.jigproject.geopulse.excel;

public class ReportDtos {

    public static class NodeReportRow {
        @ExcelColumn(header = "거점 코드", order = 1)
        public String code;
        @ExcelColumn(header = "거점명", order = 2)
        public String name;
        @ExcelColumn(header = "유형", order = 3)
        public String nodeType;
        @ExcelColumn(header = "권역", order = 4)
        public String region;
        @ExcelColumn(header = "관리 IP", order = 5)
        public String ipAddress;
        @ExcelColumn(header = "상태", order = 6)
        public String status;
        @ExcelColumn(header = "응답지연(ms)", order = 7)
        public Integer latencyMs;
        @ExcelColumn(header = "CPU(%)", order = 8)
        public Integer cpuUsage;
        @ExcelColumn(header = "경도(EPSG:4326)", order = 9)
        public Double longitude;
        @ExcelColumn(header = "위도(EPSG:4326)", order = 10)
        public Double latitude;
    }

    public static class LinkReportRow {
        @ExcelColumn(header = "회선 코드", order = 1)
        public String code;
        @ExcelColumn(header = "회선명", order = 2)
        public String name;
        @ExcelColumn(header = "출발 거점", order = 3)
        public String sourceName;
        @ExcelColumn(header = "도착 거점", order = 4)
        public String targetName;
        @ExcelColumn(header = "거리(km)", order = 5)
        public Double distanceKm;
        @ExcelColumn(header = "총 대역폭(Mbps)", order = 6)
        public Integer bandwidthMbps;
        @ExcelColumn(header = "사용량(Mbps)", order = 7)
        public Integer usedMbps;
        @ExcelColumn(header = "상태", order = 8)
        public String status;
    }

    public static class EventReportRow {
        @ExcelColumn(header = "발생 시각", order = 1)
        public String createdAt;
        @ExcelColumn(header = "유형", order = 2)
        public String eventType;
        @ExcelColumn(header = "심각도", order = 3)
        public String severity;
        @ExcelColumn(header = "대상 거점", order = 4)
        public String nodeName;
        @ExcelColumn(header = "대상 회선", order = 5)
        public String linkName;
        @ExcelColumn(header = "내용", order = 6)
        public String message;
        @ExcelColumn(header = "영향 범위", order = 7)
        public String affectedSummary;
    }

    public static class AuditReportRow {
        @ExcelColumn(header = "작업 시각", order = 1)
        public String createdAt;
        @ExcelColumn(header = "구분", order = 2)
        public String action;
        @ExcelColumn(header = "대상 유형", order = 3)
        public String targetType;
        @ExcelColumn(header = "대상 코드", order = 4)
        public String targetCode;
        @ExcelColumn(header = "대상명", order = 5)
        public String targetName;
        @ExcelColumn(header = "작업자", order = 6)
        public String actor;
        @ExcelColumn(header = "요약", order = 7)
        public String summary;
        @ExcelColumn(header = "변경 상세", order = 8)
        public String changesDetail;
    }
}
