# GeoPulse — 전국 시·군·구청 GIS 네트워크 · 라우팅 관제 시스템

Java 11, Spring Boot 2.7, PostgreSQL/PostGIS, OpenLayers 기반으로 구축한 GIS 시설물 관리 및 실시간 네트워크·라우팅 관제 웹 애플리케이션입니다.

## 기술 스택
- **Backend**: Java 11, Spring Boot 2.7, Spring Data JPA, JdbcTemplate, Gradle
- **Spatial DB**: PostgreSQL 15 + PostGIS 3.4 (`Point`, `LineString`, `GIST`, `ST_Length`, `ST_DWithin`, `WITH RECURSIVE` CTE)
- **Concurrency & Realtime**: `ThreadPoolExecutor` 병렬 가상 폴링, `LinkedBlockingQueue` 비동기 Traceroute 워커, Spring Event + `SseEmitter` (SSE)
- **Reporting**: Apache POI `SXSSFWorkbook` + `@ExcelColumn` 리플렉션 멀티시트 스트리밍 엑셀
- **Frontend**: OpenLayers 10 (로컬 번들), 국토교통부 VWorld WMTS 서버 프록시 (일반/야간/위성+지명/OSM)

## 주요 기능
- 전국 38개 시·군·구청 시설물 & 61개 광역 회선 PostGIS 적재 및 복합 검색
- 시설물 개별 상세·수정·위치 이동(연결 회선 실거리 자동 재계산)·삭제 및 변경 이력(`audit_logs`) 추적
- 지도 길이/면적 측정(`ESC`·취소 버튼 초기화) 및 PostGIS `ST_DWithin` 반경 검색
- 전국 10개 BGP/OSPF/MPLS 주·예비 라우팅 경로 시각화(실시간 Failover 연동) 및 `WITH RECURSIVE` 최단 경로 Top 5
- 라우터 홉별 비동기 정밀 진단(Traceroute) 및 단절 지점 지도 강조

## 빠른 실행
```bash
cp .env.example .env
# .env 파일에 DB_PASSWORD 및 VWORLD_API_KEY(선택) 입력
docker compose up -d --build
```
접속: `http://localhost:18095/gis-monitor/`
