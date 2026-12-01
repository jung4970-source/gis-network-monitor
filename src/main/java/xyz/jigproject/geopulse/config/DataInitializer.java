package xyz.jigproject.geopulse.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;
import xyz.jigproject.geopulse.domain.NetworkNode;
import xyz.jigproject.geopulse.domain.RoutingPath;
import xyz.jigproject.geopulse.repository.*;
import xyz.jigproject.geopulse.service.NetworkService;

import java.util.*;

@Component
public class DataInitializer implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(DataInitializer.class);

    private final NetworkNodeRepository nodeRepo;
    private final NetworkLinkRepository linkRepo;
    private final MonitorEventRepository eventRepo;
    private final AuditLogRepository auditRepo;
    private final RoutingPathRepository routingRepo;
    private final NetworkService networkService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public DataInitializer(
            NetworkNodeRepository nodeRepo,
            NetworkLinkRepository linkRepo,
            MonitorEventRepository eventRepo,
            AuditLogRepository auditRepo,
            RoutingPathRepository routingRepo,
            NetworkService networkService
    ) {
        this.nodeRepo = nodeRepo;
        this.linkRepo = linkRepo;
        this.eventRepo = eventRepo;
        this.auditRepo = auditRepo;
        this.routingRepo = routingRepo;
        this.networkService = networkService;
    }

    @Override
    public void run(String... args) {
        // Auto-upgrade legacy 12-node Seoul-only seed to nationwide 38-node 시·군·구청 topology
        boolean hasNationwide = nodeRepo.findByCode("CITY-BUSAN").isPresent() && routingRepo.count() > 0;
        if (hasNationwide) {
            log.info("Nationwide GIS topology already seeded ({} nodes, {} links, {} routing paths).",
                    nodeRepo.count(), linkRepo.count(), routingRepo.count());
            return;
        }

        log.info("Seeding realistic nationwide Korea 시·군·구청 GIS network topology & routing paths...");
        routingRepo.deleteAll();
        linkRepo.deleteAll();
        nodeRepo.deleteAll();
        eventRepo.deleteAll();
        auditRepo.deleteAll();

        Map<String, NetworkNode> n = new LinkedHashMap<>();

        // ==================== 수도권 (11) ====================
        n.put("SEOUL", addNode("CITY-SEOUL", "서울특별시청", "CORE_DC", "서울 중구", "10.10.1.1", 126.9780, 37.5665, "전국 행정·백본 중앙 통합 코어 데이터센터 (AS65001)"));
        n.put("GANGNAM", addNode("GU-GANGNAM", "강남구청", "REGION_HUB", "서울 강남구", "10.10.2.10", 127.0475, 37.5172, "서울 동남권 트래픽 및 남부 간선 분기 허브"));
        n.put("YEONGDEUNGPO", addNode("GU-YDP", "영등포구청", "REGION_HUB", "서울 영등포구", "10.10.3.10", 126.8963, 37.5264, "서울 서남·여의도 권역 광역 라우팅 허브"));
        n.put("MAPO", addNode("GU-MAPO", "마포구청", "EDGE_ROUTER", "서울 마포구", "10.10.4.20", 126.9018, 37.5662, "서울 서북권 미디어·행정 엣지 라우터"));
        n.put("SONGPA", addNode("GU-SONGPA", "송파구청", "EDGE_ROUTER", "서울 송파구", "10.10.5.20", 127.1059, 37.5145, "서울 동부·강원 연계 엣지 라우터"));
        n.put("INCHEON", addNode("CITY-INCHEON", "인천광역시청", "CORE_DC", "인천 남동구", "10.20.1.1", 126.7052, 37.4563, "서해안·국제관문 광역 코어 센터 (AS65002)"));
        n.put("YEONSU", addNode("GU-YEONSU", "인천 연수구청", "IOT_GATEWAY", "인천 연수구", "10.20.2.30", 126.6783, 37.4102, "송도 스마트시티·항만 물류 IoT 게이트웨이"));
        n.put("GOYANG", addNode("CITY-GOYANG", "고양특례시청", "EDGE_ROUTER", "경기 고양시", "10.21.1.20", 126.8320, 37.6584, "경기 서북부 행정·재난망 엣지 라우터"));
        n.put("SEONGNAM", addNode("CITY-SEONGNAM", "성남시청", "REGION_HUB", "경기 성남시", "10.21.2.10", 127.1265, 37.4200, "판교·분당 클라우드 및 경부 백본 집선 허브"));
        n.put("SUWON", addNode("CITY-SUWON", "수원특례시청", "CORE_DC", "경기 수원시", "10.21.3.1", 127.0286, 37.2636, "경기 남부 광역 통합 데이터센터 (AS65003)"));
        n.put("YONGIN", addNode("CITY-YONGIN", "용인특례시청", "EDGE_ROUTER", "경기 용인시", "10.21.4.20", 127.1775, 37.2411, "경기 동남 반도체·산업단지 엣지 라우터"));

        // ==================== 강원권 (4) ====================
        n.put("CHUNCHEON", addNode("CITY-CHUNCHEON", "춘천시청", "REGION_HUB", "강원 춘천시", "10.30.1.10", 127.7298, 37.8813, "강원 영서 북부 행정망 중계 허브"));
        n.put("WONJU", addNode("CITY-WONJU", "원주시청", "REGION_HUB", "강원 원주시", "10.30.2.10", 127.9202, 37.3422, "강원 영서 남부·중부내륙 분기 허브"));
        n.put("GANGNEUNG", addNode("CITY-GANGNEUNG", "강릉시청", "REGION_HUB", "강원 강릉시", "10.30.3.10", 128.8761, 37.7519, "강원 영동·동해안 간선 중계 허브"));
        n.put("SOKCHO", addNode("CITY-SOKCHO", "속초시청", "IOT_GATEWAY", "강원 속초시", "10.30.4.30", 128.5918, 38.2070, "동해 북부 연안·산불 감시 IoT 게이트웨이"));

        // ==================== 충청권 (6) ====================
        n.put("CHEONAN", addNode("CITY-CHEONAN", "천안시청", "REGION_HUB", "충남 천안시", "10.40.1.10", 127.1139, 36.8151, "수도권-중부권 경부·서해안 핵심 분기 허브"));
        n.put("CHEONGJU", addNode("CITY-CHEONGJU", "청주시청", "REGION_HUB", "충북 청주시", "10.40.2.10", 127.4897, 36.6424, "충북 중부내륙 광역 라우팅 허브"));
        n.put("CHUNGJU", addNode("CITY-CHUNGJU", "충주시청", "EDGE_ROUTER", "충북 충주시", "10.40.3.20", 127.9259, 36.9910, "충북 북부·중부내륙 우회 엣지 라우터"));
        n.put("SEJONG", addNode("CITY-SEJONG", "세종특별자치시청", "CORE_DC", "세종특별자치시", "10.40.4.1", 127.2890, 36.4801, "정부 행정 클라우드 중부 백본 코어 센터"));
        n.put("DAEJEON", addNode("CITY-DAEJEON", "대전광역시청", "CORE_DC", "대전 서구", "10.40.5.1", 127.3845, 36.3504, "전국 중앙 십자 백본(경부·호남 교차) 코어 데이터센터 (AS65004)"));
        n.put("HONGSEONG", addNode("GUN-HONGSEONG", "홍성군청", "EDGE_ROUTER", "충남 홍성군", "10.40.6.20", 126.6608, 36.6013, "충남 내포·서해안 광역 연계 엣지 라우터"));

        // ==================== 전라권 (5) ====================
        n.put("JEONJU", addNode("CITY-JEONJU", "전주시청", "REGION_HUB", "전북 전주시", "10.50.1.10", 127.1480, 35.8242, "전북 내륙·호남 간선 중계 허브"));
        n.put("GUNSAN", addNode("CITY-GUNSAN", "군산시청", "EDGE_ROUTER", "전북 군산시", "10.50.2.20", 126.7366, 35.9676, "서해안 산업·항만 연계 엣지 라우터"));
        n.put("GWANGJU", addNode("CITY-GWANGJU", "광주광역시청", "CORE_DC", "광주 서구", "10.50.3.1", 126.8514, 35.1601, "호남권 광역 통합 코어 데이터센터 (AS65005)"));
        n.put("MOKPO", addNode("CITY-MOKPO", "목포시청", "REGION_HUB", "전남 목포시", "10.50.4.10", 126.3922, 34.8118, "서남해안·제주 해저케이블 육양 중계 허브"));
        n.put("YEOSU", addNode("CITY-YEOSU", "여수시청", "IOT_GATEWAY", "전남 여수시", "10.50.5.30", 127.6622, 34.7604, "남해안 국가산단·해양 IoT 게이트웨이"));

        // ==================== 대구·경북권 (5) ====================
        n.put("ANDONG", addNode("CITY-ANDONG", "안동시청", "REGION_HUB", "경북 안동시", "10.60.1.10", 128.7294, 36.5684, "경북 북부 도청신도시 광역 행정 허브"));
        n.put("GUMI", addNode("CITY-GUMI", "구미시청", "EDGE_ROUTER", "경북 구미시", "10.60.2.20", 128.3446, 36.1195, "경북 서부 국가산단 경부선 중계 라우터"));
        n.put("DAEGU", addNode("CITY-DAEGU", "대구광역시청", "CORE_DC", "대구 중구", "10.60.3.1", 128.6014, 35.8714, "영남 내륙 광역 코어 데이터센터 (AS65006)"));
        n.put("POHANG", addNode("CITY-POHANG", "포항시청", "REGION_HUB", "경북 포항시", "10.60.4.10", 129.3435, 36.0190, "동해안 남부 산업·해양 중계 허브"));
        n.put("GYEONGJU", addNode("CITY-GYEONGJU", "경주시청", "EDGE_ROUTER", "경북 경주시", "10.60.5.20", 129.2247, 35.8562, "경부-동해안 연계 엣지 라우터"));

        // ==================== 부산·울산·경남권 (5) ====================
        n.put("ULSAN", addNode("CITY-ULSAN", "울산광역시청", "REGION_HUB", "울산 남구", "10.70.1.10", 129.3114, 35.5384, "동남권 산업·동해안 간선 허브"));
        n.put("BUSAN", addNode("CITY-BUSAN", "부산광역시청", "CORE_DC", "부산 연제구", "10.70.2.1", 129.0750, 35.1798, "영남·국제 해저케이블 동남권 코어 센터 (AS65007)"));
        n.put("GIMHAE", addNode("CITY-GIMHAE", "김해시청", "EDGE_ROUTER", "경남 김해시", "10.70.3.20", 128.8894, 35.2285, "부산-창원 광역 연계 엣지 라우터"));
        n.put("CHANGWON", addNode("CITY-CHANGWON", "창원특례시청", "REGION_HUB", "경남 창원시", "10.70.4.10", 128.6811, 35.2280, "경남 중부 광역 행정·산업 허브"));
        n.put("JINJU", addNode("CITY-JINJU", "진주시청", "EDGE_ROUTER", "경남 진주시", "10.70.5.20", 128.1076, 35.1800, "경남 서부·남해안 횡단 엣지 라우터"));

        // ==================== 제주권 (2) ====================
        n.put("JEJU", addNode("CITY-JEJU", "제주시청", "REGION_HUB", "제주 제주시", "10.80.1.10", 126.5312, 33.4996, "제주권 해저케이블 종단 광역 허브"));
        n.put("SEOGWIPO", addNode("CITY-SEOGWIPO", "서귀포시청", "IOT_GATEWAY", "제주 서귀포시", "10.80.2.30", 126.5600, 33.2541, "제주 남부 기상·스마트관광 IoT 게이트웨이"));

        // ==================== 전국 현실적 백본 & 지선 회선 (54개) ====================
        // 수도권 메시
        addLink(n, "SEOUL", "GANGNAM", "서울시청-강남구청 간선", 10000);
        addLink(n, "SEOUL", "YEONGDEUNGPO", "서울시청-영등포구청 간선", 10000);
        addLink(n, "SEOUL", "MAPO", "서울시청-마포구청 간선", 5000);
        addLink(n, "SEOUL", "SONGPA", "서울시청-송파구청 간선", 5000);
        addLink(n, "GANGNAM", "SONGPA", "강남-송파 동남 링", 10000);
        addLink(n, "GANGNAM", "SEONGNAM", "강남-성남 경부 북단", 10000);
        addLink(n, "SONGPA", "SEONGNAM", "송파-성남 동부 우회", 5000);
        addLink(n, "MAPO", "GOYANG", "마포-고양 서북 간선", 5000);
        addLink(n, "MAPO", "YEONGDEUNGPO", "마포-영등포 한강 횡단", 5000);
        addLink(n, "YEONGDEUNGPO", "INCHEON", "영등포-인천 경인 백본", 10000);
        addLink(n, "YEONGDEUNGPO", "SUWON", "영등포-수원 서남 백본", 10000);
        addLink(n, "INCHEON", "YEONSU", "인천시청-연수구청(송도)", 5000);
        addLink(n, "INCHEON", "GOYANG", "인천-고양 외곽 링", 2000);
        addLink(n, "YEONSU", "SUWON", "연수-수원 서해안 연계", 5000);
        addLink(n, "SEONGNAM", "SUWON", "성남-수원 경부 주간선", 10000);
        addLink(n, "SEONGNAM", "YONGIN", "성남-용인 분당선 연계", 5000);
        addLink(n, "SUWON", "YONGIN", "수원-용인 남부 링", 5000);

        // 강원권
        addLink(n, "SEOUL", "CHUNCHEON", "서울-춘천 경춘 백본", 5000);
        addLink(n, "SONGPA", "WONJU", "송파-원주 영동 서부 간선", 10000);
        addLink(n, "CHUNCHEON", "WONJU", "춘천-원주 영서 종축", 5000);
        addLink(n, "CHUNCHEON", "SOKCHO", "춘천-속초 미시령 회선", 2000);
        addLink(n, "WONJU", "GANGNEUNG", "원주-강릉 영동 주간선", 10000);
        addLink(n, "GANGNEUNG", "SOKCHO", "강릉-속초 동해 북부", 2000);

        // 충청권 & 중부내륙
        addLink(n, "SUWON", "CHEONAN", "수원-천안 경부 주간선", 10000);
        addLink(n, "YONGIN", "CHEONGJU", "용인-청주 중부 간선", 10000);
        addLink(n, "WONJU", "CHUNGJU", "원주-충주 중부내륙 북부", 5000);
        addLink(n, "YONGIN", "CHUNGJU", "용인-충주 내륙 우회", 5000);
        addLink(n, "CHEONAN", "SEJONG", "천안-세종 행정 백본", 10000);
        addLink(n, "CHEONAN", "CHEONGJU", "천안-청주 충청 횡단", 5000);
        addLink(n, "CHEONAN", "HONGSEONG", "천안-홍성 충남 서부선", 5000);
        addLink(n, "YEONSU", "HONGSEONG", "송도-홍성 서해안 광역", 5000);
        addLink(n, "SEJONG", "DAEJEON", "세종-대전 중부 코어 직결", 10000);
        addLink(n, "CHEONGJU", "DAEJEON", "청주-대전 경부 우회", 10000);
        addLink(n, "CHEONGJU", "CHUNGJU", "청주-충주 충북 종축", 5000);

        // 전라권 & 서해안
        addLink(n, "HONGSEONG", "GUNSAN", "홍성-군산 서해안 간선", 5000);
        addLink(n, "DAEJEON", "JEONJU", "대전-전주 호남 주간선", 10000);
        addLink(n, "GUNSAN", "JEONJU", "군산-전주 전북 횡단", 5000);
        addLink(n, "JEONJU", "GWANGJU", "전주-광주 호남 주간선", 10000);
        addLink(n, "GUNSAN", "MOKPO", "군산-목포 서해안 우회", 5000);
        addLink(n, "GWANGJU", "MOKPO", "광주-목포 서남 간선", 10000);
        addLink(n, "GWANGJU", "YEOSU", "광주-여수 전남 동부선", 5000);
        addLink(n, "MOKPO", "YEOSU", "목포-여수 남해안 서부", 2000);

        // 대구·경북권
        addLink(n, "CHUNGJU", "ANDONG", "충주-안동 중앙선 백본", 5000);
        addLink(n, "DAEJEON", "GUMI", "대전-구미 경부 주간선", 10000);
        addLink(n, "GUMI", "DAEGU", "구미-대구 경부 주간선", 10000);
        addLink(n, "ANDONG", "DAEGU", "안동-대구 중앙선 남부", 5000);
        addLink(n, "ANDONG", "POHANG", "안동-포항 경북 동부선", 5000);
        addLink(n, "GANGNEUNG", "POHANG", "강릉-포항 동해안 광역 간선", 5000);
        addLink(n, "DAEGU", "GYEONGJU", "대구-경주 경부 남부", 10000);
        addLink(n, "POHANG", "GYEONGJU", "포항-경주 동해 연계", 5000);
        addLink(n, "DAEGU", "GWANGJU", "대구-광주 달빛 내륙 횡단", 5000);

        // 부산·울산·경남권
        addLink(n, "GYEONGJU", "ULSAN", "경주-울산 동해 남부선", 10000);
        addLink(n, "ULSAN", "BUSAN", "울산-부산 동남 주간선", 10000);
        addLink(n, "DAEGU", "CHANGWON", "대구-창원 중부내륙 남부", 10000);
        addLink(n, "CHANGWON", "GIMHAE", "창원-김해 경남 동부", 5000);
        addLink(n, "GIMHAE", "BUSAN", "김해-부산 낙동강 간선", 10000);
        addLink(n, "CHANGWON", "JINJU", "창원-진주 남해 주간선", 5000);
        addLink(n, "YEOSU", "JINJU", "여수-진주 남해안 횡단", 5000);

        // 제주권 해저케이블 (이중화: 목포↔제주, 여수↔제주)
        addLink(n, "MOKPO", "JEJU", "목포-제주 제1 해저 간선", 5000);
        addLink(n, "YEOSU", "JEJU", "여수-제주 제2 해저 우회선", 5000);
        addLink(n, "JEJU", "SEOGWIPO", "제주시-서귀포시 한라 횡단", 2000);

        // ==================== 전국 현실적 라우팅 연결 경로 (10개: 주 경로 + 예비 우회 경로) ====================
        addRouting(n, "RT-KR-01", "서울 ↔ 부산 경부 주간선 BGP 경로", "BGP", "전국 핵심 백본", 10,
                List.of("SEOUL", "GANGNAM", "SEONGNAM", "SUWON", "CHEONAN", "SEJONG", "DAEJEON", "GUMI", "DAEGU", "GYEONGJU", "ULSAN", "BUSAN"),
                List.of("SEOUL", "SONGPA", "WONJU", "CHUNGJU", "ANDONG", "DAEGU", "CHANGWON", "GIMHAE", "BUSAN"),
                "수도권-동남권 핵심 BGP 백본. 경부선 장애 시 중앙선(원주-충주-안동-창원)으로 자동 우회합니다.");

        addRouting(n, "RT-KR-02", "서울 ↔ 광주 호남 광역 백본 경로", "BGP", "호남권 간선", 20,
                List.of("SEOUL", "GANGNAM", "SEONGNAM", "SUWON", "CHEONAN", "SEJONG", "DAEJEON", "JEONJU", "GWANGJU"),
                List.of("SEOUL", "YEONGDEUNGPO", "INCHEON", "YEONSU", "HONGSEONG", "GUNSAN", "MOKPO", "GWANGJU"),
                "경부-호남 주간선 경로이며 중부권 장애 시 서해안 축(인천-홍성-군산-목포)으로 자동 절체됩니다.");

        addRouting(n, "RT-KR-03", "서울 ↔ 제주 해저 이중화 라우팅 경로", "MPLS", "도서 해저 광역망", 30,
                List.of("SEOUL", "YEONGDEUNGPO", "SUWON", "CHEONAN", "SEJONG", "DAEJEON", "JEONJU", "GWANGJU", "MOKPO", "JEJU", "SEOGWIPO"),
                List.of("SEOUL", "GANGNAM", "SEONGNAM", "YONGIN", "CHEONGJU", "DAEJEON", "JEONJU", "GWANGJU", "YEOSU", "JEJU", "SEOGWIPO"),
                "목포 제1 해저케이블을 주 경로로, 여수 제2 해저케이블을 예비 경로로 이중화한 도서 백본입니다.");

        addRouting(n, "RT-KR-04", "인천 ↔ 강릉 수도권-영동 동서 횡단 경로", "OSPF", "동서 횡단망", 40,
                List.of("INCHEON", "YEONGDEUNGPO", "SEOUL", "SONGPA", "WONJU", "GANGNEUNG"),
                List.of("INCHEON", "GOYANG", "MAPO", "SEOUL", "CHUNCHEON", "SOKCHO", "GANGNEUNG"),
                "영동고속도로 축(송파-원주-강릉) OSPF 주 경로 및 경춘-속초 북부 우회 경로입니다.");

        addRouting(n, "RT-KR-05", "세종·대전 ↔ 포항 중부-동해안 횡단 경로", "OSPF", "행정·산업 연계", 50,
                List.of("SEJONG", "DAEJEON", "GUMI", "DAEGU", "GYEONGJU", "POHANG"),
                List.of("SEJONG", "CHEONAN", "CHEONGJU", "CHUNGJU", "ANDONG", "POHANG"),
                "정부 행정 코어(세종/대전)와 동해안 산업 거점(포항)을 연결하는 이중화 횡단 경로입니다.");

        addRouting(n, "RT-KR-06", "광주 ↔ 부산 남해안 횡단 경로", "BGP", "남부권 횡단망", 60,
                List.of("GWANGJU", "YEOSU", "JINJU", "CHANGWON", "GIMHAE", "BUSAN"),
                List.of("GWANGJU", "DAEGU", "GYEONGJU", "ULSAN", "BUSAN"),
                "호남-영남 남해안 직결 경로(여수-진주-창원) 및 달빛 내륙(대구) 우회 백본입니다.");

        addRouting(n, "RT-KR-07", "천안 ↔ 안동 중부-경북북부 연계 경로", "OSPF", "광역 행정망", 70,
                List.of("CHEONAN", "CHEONGJU", "CHUNGJU", "ANDONG"),
                List.of("CHEONAN", "SEJONG", "DAEJEON", "GUMI", "DAEGU", "ANDONG"),
                "충남 천안에서 충북 내륙을 거쳐 경북 도청권(안동)으로 연결되는 행정 연계 경로입니다.");

        addRouting(n, "RT-KR-08", "수원 ↔ 울산 수도권남부-동남권 산업 백본", "MPLS", "산업망 전용회선", 80,
                List.of("SUWON", "YONGIN", "CHEONGJU", "DAEJEON", "GUMI", "DAEGU", "GYEONGJU", "ULSAN"),
                List.of("SUWON", "SEONGNAM", "SONGPA", "WONJU", "GANGNEUNG", "POHANG", "GYEONGJU", "ULSAN"),
                "경기 남부-동남 산업단지를 연결하는 MPLS 전용 경로(동해안 우회 백업 포함)입니다.");

        addRouting(n, "RT-KR-09", "속초 ↔ 부산 동해안 종단 백본 경로", "OSPF", "동해안 종단망", 90,
                List.of("SOKCHO", "GANGNEUNG", "POHANG", "GYEONGJU", "ULSAN", "BUSAN"),
                List.of("SOKCHO", "CHUNCHEON", "WONJU", "CHUNGJU", "ANDONG", "DAEGU", "CHANGWON", "GIMHAE", "BUSAN"),
                "동해안 연안 시·군·구청을 수직 연결하는 연안 간선 및 내륙 백업 경로입니다.");

        addRouting(n, "RT-KR-10", "인천 연수(송도) ↔ 창원 서남-동남 물류 백본", "MPLS", "물류·클라우드 DR", 100,
                List.of("YEONSU", "SUWON", "CHEONAN", "SEJONG", "DAEJEON", "GUMI", "DAEGU", "CHANGWON"),
                List.of("YEONSU", "HONGSEONG", "GUNSAN", "JEONJU", "GWANGJU", "YEOSU", "JINJU", "CHANGWON"),
                "송도 국제물류 거점과 창원 산업 거점 간 재해복구(DR) 이중화 라우팅 경로입니다.");

        networkService.recordAudit("CREATE", "NODE", null, "KR-NATIONWIDE", "전국 38개 시·군·구청 토폴로지",
                "전국 38개 시·군·구청 · 60개 광역 회선 · 10개 BGP/OSPF/MPLS 라우팅 경로 초기화 완료",
                "수도권·강원·충청·전라·경북·경남·제주 전 권역 PostGIS 적재 완료");

        networkService.recordEvent("INFO", "INFO", null, null,
                "GeoPulse 전국 시·군·구청 GIS 네트워크 관제 토폴로지 초기화 완료 (38개 거점 · 60개 회선 · 10개 라우팅 경로)",
                "전국 병렬 가상 폴링 · Traceroute 정밀진단 · 라우팅 경로 가동", 127.3845, 36.3504);

        log.info("Seeded {} nationwide nodes, {} links, and {} routing paths successfully.",
                nodeRepo.count(), linkRepo.count(), routingRepo.count());
    }

    private NetworkNode addNode(String code, String name, String type, String region, String ip, double lng, double lat, String desc) {
        NetworkNode node = new NetworkNode();
        node.setCode(code);
        node.setName(name);
        node.setNodeType(type);
        node.setRegion(region);
        node.setIpAddress(ip);
        node.setLongitude(lng);
        node.setLatitude(lat);
        node.setDescription(desc);
        node.setStatus("NORMAL");
        node.setLatencyMs(6 + (int) (Math.random() * 9));
        node.setCpuUsage(18 + (int) (Math.random() * 22));
        return networkService.createNode(node, false);
    }

    private void addLink(Map<String, NetworkNode> map, String srcKey, String dstKey, String name, int bw) {
        NetworkNode a = map.get(srcKey);
        NetworkNode b = map.get(dstKey);
        if (a == null || b == null) return;
        // Slightly curved realistic corridor midpoint
        double dx = b.getLongitude() - a.getLongitude();
        double dy = b.getLatitude() - a.getLatitude();
        double midLng = (a.getLongitude() + b.getLongitude()) / 2.0 - dy * 0.04;
        double midLat = (a.getLatitude() + b.getLatitude()) / 2.0 + dx * 0.04;
        List<List<Double>> pts = Arrays.asList(
                Arrays.asList(a.getLongitude(), a.getLatitude()),
                Arrays.asList(Math.round(midLng * 100000.0) / 100000.0, Math.round(midLat * 100000.0) / 100000.0),
                Arrays.asList(b.getLongitude(), b.getLatitude())
        );
        networkService.createLink(a.getId(), b.getId(), name, bw, pts, false);
    }

    private void addRouting(Map<String, NetworkNode> map, String code, String name, String protocol, String serviceType,
                            int metric, List<String> primaryKeys, List<String> backupKeys, String desc) {
        try {
            List<Long> primaryIds = new ArrayList<>();
            for (String k : primaryKeys) primaryIds.add(map.get(k).getId());
            List<Long> backupIds = new ArrayList<>();
            for (String k : backupKeys) backupIds.add(map.get(k).getId());

            RoutingPath rp = new RoutingPath();
            rp.setCode(code);
            rp.setName(name);
            rp.setProtocol(protocol);
            rp.setServiceType(serviceType);
            rp.setSourceNodeId(primaryIds.get(0));
            rp.setTargetNodeId(primaryIds.get(primaryIds.size() - 1));
            rp.setPrimaryHopIds(objectMapper.writeValueAsString(primaryIds));
            rp.setBackupHopIds(objectMapper.writeValueAsString(backupIds));
            rp.setMetric(metric);
            rp.setDescription(desc);
            routingRepo.save(rp);
        } catch (Exception ex) {
            log.warn("Failed to seed routing path {}: {}", code, ex.getMessage());
        }
    }
}
