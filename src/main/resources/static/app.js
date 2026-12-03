const $ = (s) => document.querySelector(s);
const $$ = (s) => Array.from(document.querySelectorAll(s));

const API_BASE = '/gis-monitor/api';
const THEME_KEY = 'jig_portal_theme_v2';

const NODE_TYPE_LABELS = {
  CORE_DC: '광역 코어 센터',
  REGION_HUB: '권역 허브',
  EDGE_ROUTER: '엣지 라우터',
  IOT_GATEWAY: 'IoT 게이트웨이',
};

const ROUTING_STATE_LABELS = {
  PRIMARY_ACTIVE: { text: '주 경로 활성', cls: 'NORMAL' },
  FAILOVER_BACKUP: { text: '예비 우회 절체', cls: 'WARNING' },
  BOTH_DOWN: { text: '양 경로 단절', cls: 'DOWN' },
};

let state = {
  nodes: [],
  links: [],
  events: [],
  auditLogs: [],
  routingPaths: [],
  stats: {},
  autoSimulation: true,
  mapMode: 'normal',
  selectedNodeId: null,
  selectedLinkId: null,
  selectedRoutingId: null,
  highlightedLinkIds: new Set(),
  backupLinkIds: new Set(),
  routingHopBadges: [],
  activeTrace: null,
  traceHistory: [],
};

let map, baseTileLayer, hybridTileLayer, linkSource, routeSource, backupRouteSource, nodeSource, traceSource, measureSource, radiusSource;
let activeDrawInteraction = null;
let measureOverlays = [];
let currentBasemap = 'vworld-base';

function esc(str = '') {
  return String(str)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

function showToast(msg) {
  const el = $('#toast');
  el.textContent = msg;
  el.classList.remove('hidden');
  clearTimeout(showToast._t);
  showToast._t = setTimeout(() => el.classList.add('hidden'), 3400);
}

function formatDateTime(ts) {
  if (!ts) return '-';
  const d = new Date(ts);
  if (Number.isNaN(d.getTime())) return String(ts);
  return d.toLocaleString('ko-KR', { month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit' });
}

function getTheme() {
  return document.documentElement.getAttribute('data-theme') === 'dark' ? 'dark' : 'light';
}

/* ==================== BASEMAPS (VWorld Server Proxy) ==================== */
function createBasemapSource(mode) {
  if (mode === 'vworld-midnight') {
    return new ol.source.XYZ({ url: `${API_BASE}/tiles/midnight/{z}/{y}/{x}`, maxZoom: 19, attributions: '© 국토교통부 VWorld' });
  }
  if (mode === 'vworld-satellite') {
    return new ol.source.XYZ({ url: `${API_BASE}/tiles/Satellite/{z}/{y}/{x}`, maxZoom: 19, attributions: '© 국토교통부 VWorld 위성지도' });
  }
  if (mode === 'osm') {
    const isDark = getTheme() === 'dark';
    return new ol.source.XYZ({
      url: isDark
        ? 'https://{a-d}.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}{r}.png'
        : 'https://{a-d}.basemaps.cartocdn.com/rastertiles/voyager/{z}/{x}/{y}{r}.png',
      attributions: '© OpenStreetMap · © CARTO',
    });
  }
  return new ol.source.XYZ({ url: `${API_BASE}/tiles/Base/{z}/{y}/{x}`, maxZoom: 19, attributions: '© 국토교통부 VWorld' });
}

function setBasemap(mode) {
  currentBasemap = mode;
  $$('.bm-btn').forEach((b) => b.classList.toggle('active', b.dataset.bm === mode));
  if (baseTileLayer) baseTileLayer.setSource(createBasemapSource(mode));
  if (hybridTileLayer) hybridTileLayer.setVisible(mode === 'vworld-satellite');
  if (nodeSource) nodeSource.changed();
}

function syncThemeUI(syncMapWithTheme = false) {
  const isDark = getTheme() === 'dark';
  $('#btn-theme-toggle').textContent = isDark ? '라이트' : '다크';
  if (syncMapWithTheme) {
    if (currentBasemap === 'vworld-base' && isDark) setBasemap('vworld-midnight');
    else if (currentBasemap === 'vworld-midnight' && !isDark) setBasemap('vworld-base');
    else if (currentBasemap === 'osm') setBasemap('osm');
  }
}

/* ==================== OPENLAYERS MAP INIT ==================== */
function initMap() {
  currentBasemap = getTheme() === 'dark' ? 'vworld-midnight' : 'vworld-base';

  baseTileLayer = new ol.layer.Tile({ source: createBasemapSource(currentBasemap) });
  hybridTileLayer = new ol.layer.Tile({
    visible: false,
    source: new ol.source.XYZ({ url: `${API_BASE}/tiles/Hybrid/{z}/{y}/{x}`, maxZoom: 19 }),
  });

  linkSource = new ol.source.Vector();
  backupRouteSource = new ol.source.Vector();
  routeSource = new ol.source.Vector();
  nodeSource = new ol.source.Vector();
  traceSource = new ol.source.Vector();
  measureSource = new ol.source.Vector();
  radiusSource = new ol.source.Vector();

  const radiusLayer = new ol.layer.Vector({
    source: radiusSource,
    style: new ol.style.Style({
      fill: new ol.style.Fill({ color: 'rgba(37, 99, 235, 0.12)' }),
      stroke: new ol.style.Stroke({ color: '#2563eb', width: 2, lineDash: [6, 5] }),
    }),
  });

  const linkLayer = new ol.layer.Vector({
    source: linkSource,
    style: (feature) => {
      const link = feature.get('linkData');
      const status = link?.status || 'NORMAL';
      const isSelected = link && link.id === state.selectedLinkId;
      const dimmed = state.highlightedLinkIds.size > 0 || Boolean(state.activeTrace);
      let color = dimmed ? 'rgba(100, 116, 139, 0.35)' : '#16a34a';
      let width = isSelected ? 5 : dimmed ? 1.8 : 2.4;
      let lineDash = undefined;
      if (status === 'DEGRADED') {
        color = '#d97706';
        width = isSelected ? 5.5 : 3;
        lineDash = [8, 5];
      } else if (status === 'DOWN') {
        color = '#dc2626';
        width = isSelected ? 5.5 : 3.5;
        lineDash = [6, 6];
      }
      return new ol.style.Style({ stroke: new ol.style.Stroke({ color, width, lineDash }) });
    },
  });

  // Backup (failover) routing path layer — dashed amber
  const backupRouteLayer = new ol.layer.Vector({
    source: backupRouteSource,
    style: new ol.style.Style({
      stroke: new ol.style.Stroke({ color: '#f59e0b', width: 4.5, lineDash: [10, 7] }),
    }),
  });

  // Primary routing / shortest-path highlight layer — solid blue
  const routeLayer = new ol.layer.Vector({
    source: routeSource,
    style: (feature) => {
      const hopNum = feature.get('routingHopNum');
      if (hopNum) {
        const isBackup = Boolean(feature.get('isBackupHop'));
        return new ol.style.Style({
          image: new ol.style.Circle({
            radius: 10,
            fill: new ol.style.Fill({ color: isBackup ? '#d97706' : '#2563eb' }),
            stroke: new ol.style.Stroke({ color: '#ffffff', width: 2 }),
          }),
          text: new ol.style.Text({
            text: String(hopNum),
            font: '800 10px Pretendard, sans-serif',
            fill: new ol.style.Fill({ color: '#ffffff' }),
          }),
        });
      }
      return new ol.style.Style({
        stroke: new ol.style.Stroke({ color: '#2563eb', width: 6 }),
      });
    },
  });

  // Traceroute visualization layer (Passed green solid / Disconnected red pulse / Unreachable gray dashed)
  const traceLayer = new ol.layer.Vector({
    source: traceSource,
    style: (feature) => {
      const kind = feature.get('traceKind');
      if (kind === 'seg-ok') {
        return new ol.style.Style({
          stroke: new ol.style.Stroke({ color: '#10b981', width: 6 }),
        });
      }
      if (kind === 'seg-break') {
        return new ol.style.Style({
          stroke: new ol.style.Stroke({ color: '#dc2626', width: 6, lineDash: [9, 6] }),
        });
      }
      if (kind === 'seg-unreachable') {
        return new ol.style.Style({
          stroke: new ol.style.Stroke({ color: '#9ca3af', width: 4, lineDash: [5, 7] }),
        });
      }
      if (kind === 'hop-ok' || kind === 'hop-slow') {
        const num = feature.get('hopNumber');
        const fill = kind === 'hop-slow' ? '#d97706' : '#059669';
        return new ol.style.Style({
          image: new ol.style.Circle({
            radius: 11,
            fill: new ol.style.Fill({ color: fill }),
            stroke: new ol.style.Stroke({ color: '#ffffff', width: 2.5 }),
          }),
          text: new ol.style.Text({
            text: String(num),
            font: '800 11px Pretendard, sans-serif',
            fill: new ol.style.Fill({ color: '#ffffff' }),
          }),
        });
      }
      if (kind === 'hop-break') {
        const num = feature.get('hopNumber');
        const name = feature.get('hopName') || '';
        return [
          new ol.style.Style({
            image: new ol.style.Circle({
              radius: 22,
              fill: new ol.style.Fill({ color: 'rgba(220, 38, 38, 0.24)' }),
              stroke: new ol.style.Stroke({ color: '#dc2626', width: 2.5 }),
            }),
          }),
          new ol.style.Style({
            image: new ol.style.Circle({
              radius: 13,
              fill: new ol.style.Fill({ color: '#dc2626' }),
              stroke: new ol.style.Stroke({ color: '#ffffff', width: 3 }),
            }),
            text: new ol.style.Text({
              text: `✕ 단절 (Hop ${num} · ${name})`,
              offsetY: -26,
              font: '800 12px Pretendard, sans-serif',
              fill: new ol.style.Fill({ color: '#ffffff' }),
              backgroundFill: new ol.style.Fill({ color: '#b91c1c' }),
              padding: [3, 8, 3, 8],
            }),
          }),
        ];
      }
      if (kind === 'hop-unreachable') {
        const num = feature.get('hopNumber');
        return new ol.style.Style({
          image: new ol.style.Circle({
            radius: 9,
            fill: new ol.style.Fill({ color: '#6b7280' }),
            stroke: new ol.style.Stroke({ color: '#ffffff', width: 2 }),
          }),
          text: new ol.style.Text({
            text: String(num),
            font: '700 10px Pretendard, sans-serif',
            fill: new ol.style.Fill({ color: '#ffffff' }),
          }),
        });
      }
      return null;
    },
  });

  const measureLayer = new ol.layer.Vector({
    source: measureSource,
    style: new ol.style.Style({
      fill: new ol.style.Fill({ color: 'rgba(14, 165, 233, 0.18)' }),
      stroke: new ol.style.Stroke({ color: '#0284c7', width: 3, lineDash: [7, 5] }),
      image: new ol.style.Circle({
        radius: 5,
        fill: new ol.style.Fill({ color: '#0284c7' }),
        stroke: new ol.style.Stroke({ color: '#ffffff', width: 2 }),
      }),
    }),
  });

  const nodeLayer = new ol.layer.Vector({
    source: nodeSource,
    style: (feature) => {
      const node = feature.get('nodeData');
      const status = node?.status || 'NORMAL';
      const isSelected = node && node.id === state.selectedNodeId;
      const isCore = node?.nodeType === 'CORE_DC';
      const zoom = map ? map.getView().getZoom() : 7.5;
      const radius = isCore ? 9 : node?.nodeType === 'REGION_HUB' ? 7 : 6;
      const fill = status === 'DOWN' ? '#dc2626' : status === 'WARNING' ? '#d97706' : '#16a34a';
      const darkMap =
        currentBasemap === 'vworld-midnight' ||
        currentBasemap === 'vworld-satellite' ||
        (currentBasemap === 'osm' && getTheme() === 'dark');

      const showLabel = isCore || isSelected || status !== 'NORMAL' || zoom >= 9.1;

      const styles = [
        new ol.style.Style({
          image: new ol.style.Circle({
            radius: isSelected ? radius + 2.5 : radius,
            fill: new ol.style.Fill({ color: fill }),
            stroke: new ol.style.Stroke({ color: isSelected ? '#2563eb' : '#ffffff', width: isSelected ? 3.5 : 2 }),
          }),
          text: showLabel
            ? new ol.style.Text({
                text: node?.name || '',
                offsetY: -15,
                font: isCore ? '800 11px Pretendard, sans-serif' : '700 10.5px Pretendard, sans-serif',
                fill: new ol.style.Fill({ color: darkMap ? '#f3f4f6' : '#111827' }),
                stroke: new ol.style.Stroke({ color: darkMap ? '#0e1116' : '#ffffff', width: 3 }),
              })
            : undefined,
        }),
      ];

      if (status !== 'NORMAL') {
        styles.unshift(
          new ol.style.Style({
            image: new ol.style.Circle({
              radius: radius + 7,
              fill: new ol.style.Fill({
                color: status === 'DOWN' ? 'rgba(220, 38, 38, 0.24)' : 'rgba(217, 119, 6, 0.24)',
              }),
              stroke: new ol.style.Stroke({ color: fill, width: 1.5 }),
            }),
          }),
        );
      }
      return styles;
    },
  });

  map = new ol.Map({
    target: 'ol-map',
    layers: [baseTileLayer, hybridTileLayer, radiusLayer, linkLayer, backupRouteLayer, routeLayer, measureLayer, nodeLayer, traceLayer],
    view: new ol.View({
      center: ol.proj.fromLonLat([127.72, 36.28]),
      zoom: 7.3,
    }),
  });

  map.getView().on('change:resolution', () => nodeSource.changed());

  map.on('pointermove', (evt) => {
    const lonLat = ol.proj.toLonLat(evt.coordinate);
    $('#coord-hud').textContent =
      `EPSG:4326 — ${lonLat[0].toFixed(5)}, ${lonLat[1].toFixed(5)} | EPSG:3857 — ${Math.round(evt.coordinate[0])}, ${Math.round(evt.coordinate[1])}`;
    const hit = map.hasFeatureAtPixel(evt.pixel);
    map.getTargetElement().style.cursor = state.mapMode !== 'normal' ? 'crosshair' : hit ? 'pointer' : '';
  });

  map.on('singleclick', (evt) => {
    const lonLat = ol.proj.toLonLat(evt.coordinate);

    if (state.mapMode === 'pick-create') {
      $('#new-node-lng').value = lonLat[0].toFixed(5);
      $('#new-node-lat').value = lonLat[1].toFixed(5);
      $('#pick-hint').textContent = `선택 좌표: 경도 ${lonLat[0].toFixed(5)}, 위도 ${lonLat[1].toFixed(5)}`;
      setMapMode('normal');
      $('#new-node-name').focus();
      return;
    }

    if (state.mapMode === 'pick-move') {
      const lngInput = $('#edit-node-lng');
      const latInput = $('#edit-node-lat');
      if (lngInput && latInput) {
        lngInput.value = lonLat[0].toFixed(5);
        latInput.value = lonLat[1].toFixed(5);
        showToast(`새 위치 지정 완료 (${lonLat[0].toFixed(5)}, ${lonLat[1].toFixed(5)}). [수정 저장]을 눌러 반영하세요.`);
      }
      setMapMode('normal');
      return;
    }

    if (state.mapMode === 'radius') {
      runRadiusSearch(lonLat[0], lonLat[1], Number($('#radius-km-select').value) || 30000);
      setMapMode('normal');
      return;
    }

    if (state.mapMode === 'measure-dist' || state.mapMode === 'measure-area') {
      return;
    }

    const feature = map.forEachFeatureAtPixel(evt.pixel, (f) => f);
    if (!feature) return;

    if (feature.get('nodeData')) {
      openNodeDetail(feature.get('nodeData').id);
    } else if (feature.get('linkData')) {
      openLinkDetail(feature.get('linkData').id);
    }
  });
}

/* ==================== GIS INTERACTIVE TOOLS + ESC CLEAR ==================== */
function hasAnyMeasurements() {
  return (
    (measureSource && measureSource.getFeatures().length > 0) ||
    (radiusSource && radiusSource.getFeatures().length > 0) ||
    measureOverlays.length > 0
  );
}

function updateClearMeasureButton() {
  const active = hasAnyMeasurements() || state.mapMode === 'measure-dist' || state.mapMode === 'measure-area' || state.mapMode === 'radius';
  $('#tool-clear-measure').classList.toggle('active-clear', active);
}

function setMapMode(mode, bannerText = '') {
  if (activeDrawInteraction) {
    map.removeInteraction(activeDrawInteraction);
    activeDrawInteraction = null;
  }
  state.mapMode = mode;

  $('#tool-add-node').classList.toggle('active', mode === 'pick-create');
  $('#tool-measure-dist').classList.toggle('active', mode === 'measure-dist');
  $('#tool-measure-area').classList.toggle('active', mode === 'measure-area');
  $('#tool-radius').classList.toggle('active', mode === 'radius');

  const banner = $('#map-mode-banner');
  if (bannerText) {
    $('#map-mode-text').textContent = bannerText;
    banner.classList.remove('hidden');
  } else {
    banner.classList.add('hidden');
  }
  updateClearMeasureButton();
}

function formatLength(lineGeom) {
  const len = ol.sphere.getLength(lineGeom);
  return len >= 1000 ? `${(len / 1000).toFixed(2)} km` : `${Math.round(len)} m`;
}

function formatArea(polyGeom) {
  const area = ol.sphere.getArea(polyGeom);
  return area >= 1_000_000 ? `${(area / 1_000_000).toFixed(2)} km²` : `${Math.round(area).toLocaleString()} m²`;
}

function startMeasurement(type) {
  const isArea = type === 'Polygon';
  const targetMode = isArea ? 'measure-area' : 'measure-dist';
  if (state.mapMode === targetMode) {
    clearMeasurements();
    return;
  }

  setMapMode(
    targetMode,
    isArea
      ? '면적 측정 중: 클릭으로 영역을 그리고 더블클릭으로 완료하세요.'
      : '길이 측정 중: 클릭으로 거리를 측정하고 더블클릭으로 완료하세요.',
  );

  let tipEl = document.createElement('div');
  tipEl.className = 'ol-measure-tip';
  let tipOverlay = new ol.Overlay({ element: tipEl, offset: [0, -14], positioning: 'bottom-center' });
  map.addOverlay(tipOverlay);
  measureOverlays.push(tipOverlay);

  const draw = new ol.interaction.Draw({ source: measureSource, type });

  let geomListener = null;
  draw.on('drawstart', (evt) => {
    const geom = evt.feature.getGeometry();
    geomListener = geom.on('change', (e) => {
      const g = e.target;
      const output = isArea ? formatArea(g) : formatLength(g);
      const coord = isArea ? g.getInteriorPoint().getCoordinates() : g.getLastCoordinate();
      tipEl.textContent = output;
      tipOverlay.setPosition(coord);
    });
  });

  draw.on('drawend', (evt) => {
    const g = evt.feature.getGeometry();
    const output = isArea ? formatArea(g) : formatLength(g);
    const coord = isArea ? g.getInteriorPoint().getCoordinates() : g.getLastCoordinate();
    tipEl.className = 'ol-measure-tip static';
    tipEl.textContent = isArea ? `면적 ${output}` : `총 거리 ${output}`;
    tipOverlay.setPosition(coord);

    if (geomListener) ol.Observable.unByKey(geomListener);
    updateClearMeasureButton();
    showToast(`${isArea ? '면적' : '길이'} 측정 완료: ${output} (ESC 또는 [✕ 측정 취소]로 지우기)`);

    tipEl = document.createElement('div');
    tipEl.className = 'ol-measure-tip';
    tipOverlay = new ol.Overlay({ element: tipEl, offset: [0, -14], positioning: 'bottom-center' });
    map.addOverlay(tipOverlay);
    measureOverlays.push(tipOverlay);
  });

  map.addInteraction(draw);
  activeDrawInteraction = draw;
}

function clearMeasurements(silent = false) {
  const hadAnything = hasAnyMeasurements() || state.mapMode === 'measure-dist' || state.mapMode === 'measure-area' || state.mapMode === 'radius';
  measureSource.clear();
  radiusSource.clear();
  for (const ov of measureOverlays) map.removeOverlay(ov);
  measureOverlays = [];
  $('#radius-result-box').classList.add('hidden');
  setMapMode('normal');
  updateClearMeasureButton();
  if (!silent && hadAnything) {
    showToast('측정한 길이·면적·반경 표시를 모두 취소했습니다.');
  }
}

async function runRadiusSearch(lng, lat, radiusMeters) {
  radiusSource.clear();
  const center3857 = ol.proj.fromLonLat([lng, lat]);
  const cosLat = Math.cos((lat * Math.PI) / 180);
  const visualRadius = radiusMeters / Math.max(0.2, cosLat);
  radiusSource.addFeature(new ol.Feature({ geometry: new ol.geom.Circle(center3857, visualRadius) }));

  const res = await fetch(`${API_BASE}/nodes/within-radius?lng=${lng}&lat=${lat}&radiusMeters=${radiusMeters}`);
  const data = await res.json();
  const list = data.nodes || [];

  switchTab('nodes');
  $('#radius-result-title').textContent = `반경 ${(radiusMeters / 1000).toFixed(0)}km 내 시설물 (${list.length}건 · PostGIS)`;
  $('#radius-result-list').innerHTML = list.length
    ? list
        .map(
          (n) => `
      <div class="radius-item" data-id="${n.id}">
        <span><strong>${esc(n.name)}</strong> (${esc(n.region)})</span>
        <span style="color:var(--accent);font-weight:700;">${n.distanceKm} km</span>
      </div>`,
        )
        .join('')
    : '<div style="font-size:0.74rem;color:var(--muted);">선택한 반경 내에 등록된 시설물이 없습니다.</div>';

  $('#radius-result-list').querySelectorAll('.radius-item').forEach((el) => {
    el.addEventListener('click', () => {
      const id = Number(el.dataset.id);
      focusNode(id);
      openNodeDetail(id);
    });
  });

  $('#radius-result-box').classList.remove('hidden');
  updateClearMeasureButton();
  showToast(`반경 ${(radiusMeters / 1000).toFixed(0)}km 내 시설물 ${list.length}건 검색 (ESC로 지우기)`);
}

function fitMapToAllNodes() {
  if (!state.nodes.length) return;
  const extent = nodeSource.getExtent();
  if (extent && !ol.extent.isEmpty(extent)) {
    map.getView().fit(extent, { padding: [65, 65, 65, 65], duration: 450, maxZoom: 12 });
  }
}

function focusNode(id, zoom = 11.2) {
  const node = state.nodes.find((x) => x.id === id);
  if (!node) return;
  map.getView().animate({ center: ol.proj.fromLonLat([node.longitude, node.latitude]), zoom, duration: 380 });
}

/* ==================== ROUTING PATH VISUALIZATION ==================== */
function clearRoutingOverlay() {
  state.selectedRoutingId = null;
  state.highlightedLinkIds.clear();
  state.backupLinkIds.clear();
  state.routingHopBadges = [];
  renderMapFeatures();
  renderRoutingList();
}

function selectRoutingPath(rpId) {
  const rp = state.routingPaths.find((x) => x.id === rpId);
  if (!rp) return;
  clearTraceOverlay(true);

  state.selectedRoutingId = rp.id;
  state.highlightedLinkIds = new Set(rp.primary?.linkIds || []);
  state.backupLinkIds = new Set(rp.backup?.linkIds || []);

  state.routingHopBadges = [];
  (rp.primary?.hops || []).forEach((h) => {
    state.routingHopBadges.push({ lng: h.lng, lat: h.lat, hop: h.hop, isBackup: false });
  });

  renderMapFeatures();
  renderRoutingList();

  // Fit view to routing path extent
  const allCoords = [...(rp.primary?.hops || []), ...(rp.backup?.hops || [])].map((h) => ol.proj.fromLonLat([h.lng, h.lat]));
  if (allCoords.length >= 2) {
    const ext = ol.extent.boundingExtent(allCoords);
    map.getView().fit(ext, { padding: [90, 90, 90, 90], duration: 450, maxZoom: 11 });
  }
}

function renderRoutingList() {
  const proto = $('#routing-proto-filter').value;
  const filtered = (state.routingPaths || []).filter((rp) => proto === 'ALL' || rp.protocol === proto);
  const box = $('#routing-list');

  box.innerHTML = filtered.length
    ? filtered
        .map((rp) => {
          const st = ROUTING_STATE_LABELS[rp.routingState] || { text: rp.routingState, cls: 'INFO' };
          const selected = rp.id === state.selectedRoutingId;
          const pHops = rp.primary?.hops || [];
          const bHops = rp.backup?.hops || [];
          return `
        <div class="item-card rt-card ${selected ? 'selected' : ''}" data-rt-id="${rp.id}">
          <div class="item-head">
            <div style="display:flex;align-items:center;gap:5px;min-width:0;">
              <span class="proto-badge">${esc(rp.protocol)}</span>
              <span class="item-title" style="overflow:hidden;text-overflow:ellipsis;white-space:nowrap;">${esc(rp.name)}</span>
            </div>
            <span class="status-chip ${st.cls}">${st.text}</span>
          </div>
          <div class="item-meta">
            <span>주 경로: ${rp.primary?.hopCount || 0}홉 · ${rp.primary?.totalKm || 0}km (${rp.primary?.estLatencyMs || 0}ms)</span>
            <span>예비: ${rp.backup?.totalKm || 0}km</span>
          </div>
          <p class="item-desc">${esc(rp.description || '')}</p>
          ${
            selected
              ? `
            <div style="margin-top:8px;">
              <div style="font-size:0.72rem;font-weight:700;color:var(--accent);">주 경로 (파랑 실선): ${esc(pHops.map((h) => h.name).join(' → '))}</div>
              ${bHops.length ? `<div style="font-size:0.72rem;font-weight:700;color:var(--warn);margin-top:3px;">예비 우회 (주황 점선): ${esc(bHops.map((h) => h.name).join(' → '))}</div>` : ''}
              <table class="hop-table">
                <thead><tr><th>Hop</th><th>경유 라우터</th><th>Next-Hop IP</th><th>구간</th><th>상태</th></tr></thead>
                <tbody>
                  ${pHops
                    .map(
                      (h) => `
                    <tr class="hop-row ${h.status === 'DOWN' ? 'DISCONNECTED' : ''}" data-node-id="${h.nodeId}">
                      <td>${h.hop}</td>
                      <td>${esc(h.name)}</td>
                      <td>${esc(h.ipAddress)}</td>
                      <td>${h.segmentKm ? `${h.segmentKm}km` : '출발'}</td>
                      <td><span class="status-chip ${esc(h.status)}">${esc(h.status)}</span></td>
                    </tr>`,
                    )
                    .join('')}
                </tbody>
              </table>
              <div class="item-actions">
                <button type="button" class="btn btn-xs btn-primary btn-rt-trace" data-rt-id="${rp.id}">이 경로 정밀진단 (Traceroute)</button>
              </div>
            </div>`
              : ''
          }
        </div>`;
        })
        .join('')
    : '<div class="empty-note">해당 프로토콜의 라우팅 경로가 없습니다.</div>';

  box.querySelectorAll('.rt-card').forEach((card) => {
    card.addEventListener('click', (e) => {
      if (e.target.closest('.btn-rt-trace') || e.target.closest('.hop-row')) return;
      selectRoutingPath(Number(card.dataset.rtId));
    });
  });

  box.querySelectorAll('.hop-row').forEach((row) => {
    row.addEventListener('click', (e) => {
      e.stopPropagation();
      const id = Number(row.dataset.nodeId);
      focusNode(id, 10.5);
      openNodeDetail(id, false);
    });
  });

  box.querySelectorAll('.btn-rt-trace').forEach((btn) => {
    btn.addEventListener('click', (e) => {
      e.stopPropagation();
      const rtId = Number(btn.dataset.rtId);
      switchTab('diag');
      runTraceroute({ routingPathId: rtId, simulateBreak: $('#trace-sim-break').checked });
    });
  });
}

/* ==================== TRACEROUTE (HOP-BY-HOP DIAGNOSTIC) ==================== */
function clearTraceOverlay(silent = false) {
  state.activeTrace = null;
  traceSource.clear();
  linkSource?.changed();
  if (!silent) showToast('정밀 진단(Traceroute) 지도 표시를 지웠습니다.');
}

async function runTraceroute(payload) {
  const res = await fetch(`${API_BASE}/diagnostics/trace`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(payload),
  });
  const data = await res.json();
  if (!res.ok) {
    showToast(data.error || '정밀 진단 요청 실패');
    return;
  }
  $('#diag-queue-status').textContent = `Traceroute 워커 실행 중 (${data.jobId}) · 큐 대기 ${data.queueSize}건`;
  showToast(`비동기 정밀 진단(${data.jobId}: ${data.label})을 시작합니다...`);
}

function drawTraceOnMap(trace) {
  state.activeTrace = trace;
  traceSource.clear();
  linkSource.changed();

  const hops = trace.hops || [];
  if (hops.length < 2) return;

  // Draw hop-to-hop segments
  for (let i = 1; i < hops.length; i++) {
    const prev = hops[i - 1];
    const curr = hops[i];
    let segCoords = [ol.proj.fromLonLat([prev.lng, prev.lat]), ol.proj.fromLonLat([curr.lng, curr.lat])];

    // Prefer actual link waypoints if available
    if (curr.linkId) {
      const linkObj = state.links.find((l) => l.id === curr.linkId);
      if (linkObj?.waypointsJson) {
        try {
          const pts = JSON.parse(linkObj.waypointsJson);
          if (Array.isArray(pts) && pts.length >= 2) {
            segCoords = pts.map((p) => ol.proj.fromLonLat([p[0], p[1]]));
          }
        } catch {}
      }
    }

    const kind =
      curr.status === 'DISCONNECTED'
        ? 'seg-break'
        : curr.status === 'UNREACHABLE'
        ? 'seg-unreachable'
        : 'seg-ok';
    traceSource.addFeature(new ol.Feature({ geometry: new ol.geom.LineString(segCoords), traceKind: kind }));
  }

  // Draw hop markers
  for (const h of hops) {
    const kind =
      h.status === 'DISCONNECTED'
        ? 'hop-break'
        : h.status === 'UNREACHABLE'
        ? 'hop-unreachable'
        : h.status === 'SLOW'
        ? 'hop-slow'
        : 'hop-ok';
    traceSource.addFeature(new ol.Feature({
      geometry: new ol.geom.Point(ol.proj.fromLonLat([h.lng, h.lat])),
      traceKind: kind,
      hopNumber: h.hopNumber,
      hopName: h.name,
    }));
  }

  // Focus on disconnected point if broken, else fit entire traced route
  if (!trace.reachable && trace.disconnectedLng && trace.disconnectedLat) {
    map.getView().animate({
      center: ol.proj.fromLonLat([trace.disconnectedLng, trace.disconnectedLat]),
      zoom: 9.2,
      duration: 500,
    });
  } else {
    const ext = ol.extent.boundingExtent(hops.map((h) => ol.proj.fromLonLat([h.lng, h.lat])));
    map.getView().fit(ext, { padding: [90, 90, 90, 90], duration: 450, maxZoom: 11 });
  }
}

function handleDiagnosticResult(trace) {
  $('#diag-queue-status').textContent = `비동기 워커 대기 중 (큐 ${trace.remainingQueue ?? 0}건)`;
  state.traceHistory.unshift(trace);
  state.traceHistory = state.traceHistory.slice(0, 6);

  clearRoutingOverlay();
  drawTraceOnMap(trace);
  renderTraceHistory();

  if (trace.reachable) {
    showToast(`정밀 진단 완료: ${trace.fromName} → ${trace.toName} 전 구간 정상 도달 (${trace.totalRttMs}ms)`);
  } else {
    showToast(`단절 지점 감지! Hop ${trace.disconnectedHopNumber} [${trace.disconnectedNodeName}]에서 응답 끊김`);
  }
}

function renderTraceHistory() {
  const box = $('#diag-results');
  if (!state.traceHistory.length) {
    box.innerHTML = '<div class="empty-note">출발·도착 시설물을 선택하고 정밀 진단을 실행하면 경유 홉과 단절 지점이 지도에 표시됩니다.</div>';
    return;
  }

  box.innerHTML = state.traceHistory
    .map((tr, idx) => {
      const hops = tr.hops || [];
      return `
      <div class="item-card trace-card ${idx === 0 ? 'selected' : ''}" data-idx="${idx}">
        <div class="item-head">
          <span class="item-title">${esc(tr.fromName)} → ${esc(tr.toName)}</span>
          <span class="status-chip ${tr.reachable ? 'NORMAL' : 'DOWN'}">${tr.reachable ? '정상 도달' : `Hop ${tr.disconnectedHopNumber} 단절`}</span>
        </div>
        <div class="item-meta">
          <span>${esc(tr.jobId)} · ${hops.length}홉 · ${tr.totalDistanceKm} km</span>
          <span>${tr.reachable ? `RTT ${tr.totalRttMs}ms` : '연결 끊김'}</span>
        </div>
        <p class="item-desc">${esc(tr.message)}</p>
        <table class="hop-table">
          <thead><tr><th>Hop</th><th>라우터 / 시설물</th><th>IP</th><th>RTT</th><th>결과</th></tr></thead>
          <tbody>
            ${hops
              .map(
                (h) => `
              <tr class="hop-row ${esc(h.status)}" data-node-id="${h.nodeId}">
                <td>${h.hopNumber}</td>
                <td>${esc(h.name)}</td>
                <td>${esc(h.ipAddress)}</td>
                <td>${h.rttMs != null ? `${h.rttMs}ms` : '* * *'}</td>
                <td>${h.status === 'DISCONNECTED' ? '✕ 단절' : h.status === 'UNREACHABLE' ? '미도달' : h.status === 'SLOW' ? '지연' : 'OK'}</td>
              </tr>`,
              )
              .join('')}
          </tbody>
        </table>
      </div>`;
    })
    .join('');

  box.querySelectorAll('.trace-card').forEach((card) => {
    card.addEventListener('click', (e) => {
      if (e.target.closest('.hop-row')) return;
      const tr = state.traceHistory[Number(card.dataset.idx)];
      if (tr) drawTraceOnMap(tr);
    });
  });

  box.querySelectorAll('.hop-row').forEach((row) => {
    row.addEventListener('click', (e) => {
      e.stopPropagation();
      const id = Number(row.dataset.nodeId);
      focusNode(id, 10.5);
      openNodeDetail(id, false);
    });
  });
}

/* ==================== RIGHT DETAIL & EDIT DRAWER ==================== */
function closeDrawer() {
  state.selectedNodeId = null;
  state.selectedLinkId = null;
  $('#detail-drawer').classList.add('hidden');
  if (state.mapMode === 'pick-move') setMapMode('normal');
  nodeSource?.changed();
  linkSource?.changed();
}

async function openNodeDetail(nodeId, startInEditMode = false) {
  state.selectedNodeId = nodeId;
  state.selectedLinkId = null;
  nodeSource.changed();
  linkSource.changed();

  const res = await fetch(`${API_BASE}/nodes/${nodeId}`, { cache: 'no-store' });
  if (!res.ok) {
    showToast('시설물 상세 정보를 불러오지 못했습니다.');
    return;
  }
  renderNodeDrawer(await res.json(), startInEditMode);
  $('#detail-drawer').classList.remove('hidden');
}

function renderNodeDrawer(detail, editMode) {
  const n = detail.node;
  const links = detail.connectedLinks || [];
  const audits = detail.auditLogs || [];
  const routes = detail.routingPaths || [];
  const coord3857 = ol.proj.fromLonLat([n.longitude, n.latitude]);

  $('#drawer-kicker').textContent = `시설물 개별 정보 · ${n.code}`;
  $('#drawer-title').innerHTML = `${esc(n.name)} <span class="status-chip ${esc(n.status)}">${esc(n.status)}</span>`;

  const body = $('#drawer-body');
  if (editMode) {
    body.innerHTML = `
      <form id="form-edit-node" class="drawer-form">
        <div>
          <label>시설물명</label>
          <input id="edit-node-name" value="${esc(n.name)}" required />
        </div>
        <div class="form-two">
          <div>
            <label>시설물 유형</label>
            <select id="edit-node-type">
              ${Object.entries(NODE_TYPE_LABELS)
                .map(([k, lbl]) => `<option value="${k}" ${n.nodeType === k ? 'selected' : ''}>${lbl}</option>`)
                .join('')}
            </select>
          </div>
          <div>
            <label>권역</label>
            <input id="edit-node-region" value="${esc(n.region)}" required />
          </div>
        </div>
        <div>
          <label>관리 IP</label>
          <input id="edit-node-ip" value="${esc(n.ipAddress)}" required />
        </div>
        <div class="form-two">
          <div>
            <label>경도 (EPSG:4326)</label>
            <input id="edit-node-lng" type="number" step="0.00001" value="${Number(n.longitude).toFixed(5)}" required />
          </div>
          <div>
            <label>위도 (EPSG:4326)</label>
            <input id="edit-node-lat" type="number" step="0.00001" value="${Number(n.latitude).toFixed(5)}" required />
          </div>
        </div>
        <button type="button" class="btn btn-sm btn-outline full" id="btn-pick-move">📍 지도 클릭으로 위치 이동</button>
        <div>
          <label>설명</label>
          <textarea id="edit-node-desc" rows="3">${esc(n.description || '')}</textarea>
        </div>
        <div class="drawer-actions">
          <button type="submit" class="btn btn-sm btn-primary" style="flex:1;">수정 저장 (회선 거리 재계산)</button>
          <button type="button" class="btn btn-sm btn-outline" id="btn-cancel-edit">취소</button>
        </div>
      </form>`;

    $('#btn-pick-move').addEventListener('click', () => {
      setMapMode('pick-move', '지도에서 이 시설물을 이동할 새 위치를 클릭하세요.');
    });
    $('#btn-cancel-edit').addEventListener('click', () => {
      setMapMode('normal');
      renderNodeDrawer(detail, false);
    });
    $('#form-edit-node').addEventListener('submit', async (e) => {
      e.preventDefault();
      const payload = {
        name: $('#edit-node-name').value.trim(),
        nodeType: $('#edit-node-type').value,
        region: $('#edit-node-region').value.trim(),
        ipAddress: $('#edit-node-ip').value.trim(),
        longitude: Number($('#edit-node-lng').value),
        latitude: Number($('#edit-node-lat').value),
        description: $('#edit-node-desc').value.trim(),
      };
      const r = await fetch(`${API_BASE}/nodes/${n.id}`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload),
      });
      if (!r.ok) { showToast('시설물 수정 실패'); return; }
      setMapMode('normal');
      await fetchSnapshot();
      await openNodeDetail(n.id, false);
      showToast(`[${payload.name}] 수정 완료 및 변경 이력에 기록되었습니다.`);
    });
    return;
  }

  body.innerHTML = `
    <div class="drawer-actions">
      <button type="button" class="btn btn-sm btn-primary" id="btn-start-edit" style="flex:1;">정보 수정 / 위치 이동</button>
      <button type="button" class="btn btn-sm btn-danger" id="btn-del-node">삭제</button>
    </div>

    <div>
      <h4 class="drawer-sec-title">기본 · 공간 속성</h4>
      <div class="kv-table">
        <div class="kv-row"><span>시설물 코드</span><strong>${esc(n.code)}</strong></div>
        <div class="kv-row"><span>유형</span><strong>${esc(NODE_TYPE_LABELS[n.nodeType] || n.nodeType)}</strong></div>
        <div class="kv-row"><span>권역</span><strong>${esc(n.region)}</strong></div>
        <div class="kv-row"><span>관리 IP</span><strong>${esc(n.ipAddress)}</strong></div>
        <div class="kv-row"><span>응답지연 / CPU</span><strong>${n.latencyMs} ms · ${n.cpuUsage}%</strong></div>
        <div class="kv-row"><span>위경도 (4326)</span><strong>${Number(n.longitude).toFixed(5)}, ${Number(n.latitude).toFixed(5)}</strong></div>
        <div class="kv-row"><span>투영좌표 (3857)</span><strong>${Math.round(coord3857[0])}, ${Math.round(coord3857[1])}</strong></div>
        <div class="kv-row"><span>최종 갱신</span><strong>${formatDateTime(n.updatedAt)}</strong></div>
      </div>
      ${n.description ? `<p class="item-desc" style="margin-top:8px;">${esc(n.description)}</p>` : ''}
    </div>

    <div>
      <h4 class="drawer-sec-title">실시간 상태 수동 제어</h4>
      <div class="drawer-actions">
        <button type="button" class="btn btn-xs btn-outline dr-st" data-st="NORMAL" style="flex:1;">정상 복구</button>
        <button type="button" class="btn btn-xs btn-outline dr-st" data-st="WARNING" style="flex:1;">경고 시뮬</button>
        <button type="button" class="btn btn-xs btn-danger dr-st" data-st="DOWN" style="flex:1;">장애 시뮬</button>
      </div>
    </div>

    <div>
      <h4 class="drawer-sec-title">경유하는 전국 라우팅 경로 (${routes.length}건)</h4>
      <div class="sub-mini-list">
        ${
          routes.length
            ? routes
                .map((rp) => {
                  const st = ROUTING_STATE_LABELS[rp.routingState] || { text: rp.routingState, cls: 'INFO' };
                  return `
                <div class="sub-mini-item clickable dr-rt-item" data-rt-id="${rp.id}">
                  <div class="item-head">
                    <strong><span class="proto-badge">${esc(rp.protocol)}</span> ${esc(rp.name)}</strong>
                    <span class="status-chip ${st.cls}">${st.text}</span>
                  </div>
                </div>`;
                })
                .join('')
            : '<div class="empty-note" style="padding:10px;">경유하는 정책 라우팅 경로가 없습니다.</div>'
        }
      </div>
    </div>

    <div>
      <h4 class="drawer-sec-title">연결 회선 (${links.length}건)</h4>
      <div class="sub-mini-list">
        ${
          links.length
            ? links
                .map(
                  (l) => `
            <div class="sub-mini-item clickable dr-link-item" data-link-id="${l.id}">
              <div class="item-head">
                <strong>${esc(l.name)}</strong>
                <span class="status-chip ${esc(l.status)}">${esc(l.status)}</span>
              </div>
              <div class="item-meta">
                <span>상대: ${esc(l.peerName)}</span>
                <span>${l.distanceKm} km · ${l.bandwidthMbps}M</span>
              </div>
            </div>`,
                )
                .join('')
            : '<div class="empty-note" style="padding:10px;">연결된 회선이 없습니다.</div>'
        }
      </div>
    </div>

    <div>
      <h4 class="drawer-sec-title">이 시설물 변경 이력 (${audits.length}건)</h4>
      <div class="sub-mini-list">
        ${
          audits.length
            ? audits
                .map(
                  (a) => `
            <div class="sub-mini-item">
              <div class="item-head">
                <span class="status-chip ${esc(a.action)}">${esc(a.action)}</span>
                <span style="font-size:0.7rem;color:var(--muted);">${formatDateTime(a.createdAt)}</span>
              </div>
              <div style="font-weight:600;margin-top:4px;">${esc(a.summary)}</div>
              ${a.changesDetail ? `<div class="item-desc">${esc(a.changesDetail)}</div>` : ''}
            </div>`,
                )
                .join('')
            : '<div class="empty-note" style="padding:10px;">기록된 수정/생성 이력이 없습니다.</div>'
        }
      </div>
    </div>`;

  $('#btn-start-edit').addEventListener('click', () => renderNodeDrawer(detail, true));
  $('#btn-del-node').addEventListener('click', () => deleteNode(n.id, n.name));
  body.querySelectorAll('.dr-st').forEach((b) => {
    b.addEventListener('click', async () => {
      await changeNodeStatus(n.id, b.dataset.st);
      await openNodeDetail(n.id, false);
    });
  });
  body.querySelectorAll('.dr-rt-item').forEach((el) => {
    el.addEventListener('click', () => {
      switchTab('routing');
      selectRoutingPath(Number(el.dataset.rtId));
    });
  });
  body.querySelectorAll('.dr-link-item').forEach((el) => {
    el.addEventListener('click', () => openLinkDetail(Number(el.dataset.linkId)));
  });
}

function openLinkDetail(linkId) {
  const link = state.links.find((l) => l.id === linkId);
  if (!link) return;
  state.selectedLinkId = linkId;
  state.selectedNodeId = null;
  nodeSource.changed();
  linkSource.changed();

  const nodeMap = new Map(state.nodes.map((n) => [n.id, n]));
  const src = nodeMap.get(link.sourceNodeId);
  const dst = nodeMap.get(link.targetNodeId);
  const pct = link.bandwidthMbps ? Math.round((link.usedMbps / link.bandwidthMbps) * 100) : 0;

  $('#drawer-kicker').textContent = `연결 회선 정보 · ${link.code}`;
  $('#drawer-title').innerHTML = `${esc(link.name)} <span class="status-chip ${esc(link.status)}">${esc(link.status)}</span>`;

  const body = $('#drawer-body');
  body.innerHTML = `
    <div>
      <h4 class="drawer-sec-title">회선 속성 (PostGIS LineString)</h4>
      <div class="kv-table">
        <div class="kv-row"><span>출발 시설물</span><strong>${esc(src?.name || link.sourceNodeId)}</strong></div>
        <div class="kv-row"><span>도착 시설물</span><strong>${esc(dst?.name || link.targetNodeId)}</strong></div>
        <div class="kv-row"><span>PostGIS 실거리</span><strong>${link.distanceKm} km</strong></div>
        <div class="kv-row"><span>트래픽 / 대역폭</span><strong>${link.usedMbps} / ${link.bandwidthMbps} Mbps (${pct}%)</strong></div>
      </div>
    </div>

    <form id="form-edit-link" class="drawer-form">
      <h4 class="drawer-sec-title">회선 정보 수정</h4>
      <div>
        <label>회선명</label>
        <input id="edit-link-name" value="${esc(link.name)}" required />
      </div>
      <div>
        <label>대역폭 (Mbps)</label>
        <select id="edit-link-bw">
          ${[1000, 2000, 5000, 10000]
            .map((bw) => `<option value="${bw}" ${link.bandwidthMbps === bw ? 'selected' : ''}>${bw / 1000} Gbps (${bw} Mbps)</option>`)
            .join('')}
        </select>
      </div>
      <div class="drawer-actions">
        <button type="submit" class="btn btn-sm btn-primary" style="flex:1;">회선 수정 저장</button>
        <button type="button" class="btn btn-sm btn-outline" id="btn-link-trace">구간 Traceroute</button>
        <button type="button" class="btn btn-sm btn-danger" id="btn-link-del">삭제</button>
      </div>
    </form>`;

  $('#detail-drawer').classList.remove('hidden');

  $('#form-edit-link').addEventListener('submit', async (e) => {
    e.preventDefault();
    const r = await fetch(`${API_BASE}/links/${link.id}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        name: $('#edit-link-name').value.trim(),
        bandwidthMbps: Number($('#edit-link-bw').value),
      }),
    });
    if (!r.ok) { showToast('회선 수정 실패'); return; }
    await fetchSnapshot();
    openLinkDetail(link.id);
    showToast('회선 정보가 수정되고 변경 이력이 기록되었습니다.');
  });

  $('#btn-link-trace').addEventListener('click', () => {
    switchTab('diag');
    runTraceroute({ fromNodeId: link.sourceNodeId, toNodeId: link.targetNodeId, simulateBreak: false });
  });
  $('#btn-link-del').addEventListener('click', () => deleteLink(link.id));
}

/* ==================== RENDERING ==================== */
function renderMapFeatures() {
  const nodeMap = new Map(state.nodes.map((n) => [n.id, n]));

  linkSource.clear();
  routeSource.clear();
  backupRouteSource.clear();

  for (const link of state.links) {
    let pts = [];
    try { pts = JSON.parse(link.waypointsJson || '[]'); } catch {}
    if (!Array.isArray(pts) || pts.length < 2) {
      const a = nodeMap.get(link.sourceNodeId);
      const b = nodeMap.get(link.targetNodeId);
      if (!a || !b) continue;
      pts = [[a.longitude, a.latitude], [b.longitude, b.latitude]];
    }
    const coords = pts.map((p) => ol.proj.fromLonLat([p[0], p[1]]));
    linkSource.addFeature(new ol.Feature({ geometry: new ol.geom.LineString(coords), linkData: link }));

    if (state.backupLinkIds.has(link.id)) {
      backupRouteSource.addFeature(new ol.Feature({ geometry: new ol.geom.LineString(coords) }));
    }
    if (state.highlightedLinkIds.has(link.id)) {
      routeSource.addFeature(new ol.Feature({ geometry: new ol.geom.LineString(coords) }));
    }
  }

  // Routing hop number badges
  for (const hb of state.routingHopBadges) {
    routeSource.addFeature(new ol.Feature({
      geometry: new ol.geom.Point(ol.proj.fromLonLat([hb.lng, hb.lat])),
      routingHopNum: hb.hop,
      isBackupHop: hb.isBackup,
    }));
  }

  nodeSource.clear();
  for (const node of state.nodes) {
    nodeSource.addFeature(new ol.Feature({
      geometry: new ol.geom.Point(ol.proj.fromLonLat([node.longitude, node.latitude])),
      nodeData: node,
    }));
  }
}

function renderKPIs() {
  const s = state.stats || {};
  $('#kpi-total').textContent = s.totalNodes ?? state.nodes.length;
  $('#kpi-normal').textContent = s.normalNodes ?? 0;
  $('#kpi-warn').textContent = s.warningNodes ?? 0;
  $('#kpi-down').textContent = s.downNodes ?? 0;
  $('#kpi-km').textContent = `${s.totalDistanceKm ?? 0} km`;

  state.autoSimulation = s.autoSimulation !== false;
  const simBtn = $('#btn-toggle-sim');
  simBtn.textContent = state.autoSimulation ? '자동감시 ON' : '자동감시 OFF';
  simBtn.classList.toggle('active-sim', state.autoSimulation);
}

function renderNodeList() {
  const q = ($('#node-search').value || '').trim().toLowerCase();
  const type = $('#node-type-filter').value;
  const st = $('#node-status-filter').value;
  const hasFilter = Boolean(q) || type !== 'ALL' || st !== 'ALL';
  $('#btn-clear-search').classList.toggle('hidden', !hasFilter);

  const filtered = state.nodes.filter((n) => {
    if (st !== 'ALL' && n.status !== st) return false;
    if (type !== 'ALL' && n.nodeType !== type) return false;
    if (!q) return true;
    return (
      n.name.toLowerCase().includes(q) ||
      n.code.toLowerCase().includes(q) ||
      n.region.toLowerCase().includes(q) ||
      n.ipAddress.toLowerCase().includes(q) ||
      (n.description || '').toLowerCase().includes(q)
    );
  });

  $('#node-count-label').textContent = `검색 결과 ${filtered.length}건 / 전체 ${state.nodes.length}건`;

  $('#nodes-list').innerHTML = filtered.length
    ? filtered
        .map(
          (n) => `
      <div class="item-card ${n.id === state.selectedNodeId ? 'selected' : ''}" data-node-id="${n.id}">
        <div class="item-head">
          <span class="item-title">${esc(n.name)}</span>
          <span class="status-chip ${esc(n.status)}">${esc(n.status)}</span>
        </div>
        <div class="item-meta">
          <span>${esc(NODE_TYPE_LABELS[n.nodeType] || n.nodeType)} · ${esc(n.region)}</span>
          <span>${n.latencyMs}ms · CPU ${n.cpuUsage}%</span>
        </div>
        <div class="item-actions">
          <button type="button" class="btn btn-xs btn-primary act-detail" data-id="${n.id}">상세정보</button>
          <button type="button" class="btn btn-xs btn-outline act-edit" data-id="${n.id}">수정</button>
          <button type="button" class="btn btn-xs btn-danger act-del" data-id="${n.id}" data-name="${esc(n.name)}">삭제</button>
        </div>
      </div>`,
        )
        .join('')
    : '<div class="empty-note">검색 조건에 맞는 시설물이 없습니다.</div>';

  $('#nodes-list').querySelectorAll('.item-card').forEach((card) => {
    card.addEventListener('click', (e) => {
      if (e.target.closest('button')) return;
      const id = Number(card.dataset.nodeId);
      focusNode(id);
      openNodeDetail(id, false);
    });
  });
  $('#nodes-list').querySelectorAll('.act-detail').forEach((b) => {
    b.addEventListener('click', (e) => {
      e.stopPropagation();
      const id = Number(b.dataset.id);
      focusNode(id);
      openNodeDetail(id, false);
    });
  });
  $('#nodes-list').querySelectorAll('.act-edit').forEach((b) => {
    b.addEventListener('click', (e) => {
      e.stopPropagation();
      const id = Number(b.dataset.id);
      focusNode(id);
      openNodeDetail(id, true);
    });
  });
  $('#nodes-list').querySelectorAll('.act-del').forEach((b) => {
    b.addEventListener('click', (e) => {
      e.stopPropagation();
      deleteNode(Number(b.dataset.id), b.dataset.name);
    });
  });
}

function renderAuditLogs() {
  const q = ($('#audit-search').value || '').trim().toLowerCase();
  const act = $('#audit-action-filter').value;
  const tt = $('#audit-target-filter').value;

  const filtered = (state.auditLogs || []).filter((a) => {
    if (act !== 'ALL' && a.action !== act) return false;
    if (tt !== 'ALL' && a.targetType !== tt) return false;
    if (!q) return true;
    return (
      (a.targetName || '').toLowerCase().includes(q) ||
      (a.targetCode || '').toLowerCase().includes(q) ||
      (a.summary || '').toLowerCase().includes(q) ||
      (a.changesDetail || '').toLowerCase().includes(q)
    );
  });

  $('#audit-list').innerHTML = filtered.length
    ? filtered
        .map(
          (a) => `
      <div class="item-card audit-card" data-target-type="${esc(a.targetType)}" data-target-id="${a.targetId ?? ''}">
        <div class="item-head">
          <div>
            <span class="status-chip ${esc(a.action)}">${esc(a.action)}</span>
            <span style="font-size:0.72rem;font-weight:700;margin-left:4px;color:var(--muted);">${a.targetType === 'LINK' ? '회선' : '시설물'}</span>
          </div>
          <span style="font-size:0.7rem;color:var(--muted);">${formatDateTime(a.createdAt)}</span>
        </div>
        <div style="font-size:0.81rem;font-weight:700;margin-top:5px;">${esc(a.summary)}</div>
        ${a.changesDetail ? `<p class="item-desc">${esc(a.changesDetail)}</p>` : ''}
      </div>`,
        )
        .join('')
    : '<div class="empty-note">기록된 생성·수정·삭제 이력이 없습니다.</div>';

  $('#audit-list').querySelectorAll('.audit-card').forEach((card) => {
    card.addEventListener('click', () => {
      const id = Number(card.dataset.targetId);
      if (!id) return;
      if (card.dataset.targetType === 'NODE' && state.nodes.some((n) => n.id === id)) {
        focusNode(id);
        openNodeDetail(id, false);
      } else if (card.dataset.targetType === 'LINK' && state.links.some((l) => l.id === id)) {
        openLinkDetail(id);
      }
    });
  });
}

function syncSelectOptions() {
  const fillNodes = (sel, preferredCode, fallbackIdx = 0) => {
    const el = $(sel);
    if (!el) return;
    const prev = el.value;
    el.innerHTML = state.nodes.map((n) => `<option value="${n.id}">${esc(n.name)} (${esc(n.region)})</option>`).join('');
    if (prev && state.nodes.some((n) => String(n.id) === prev)) {
      el.value = prev;
    } else {
      const pref = preferredCode ? state.nodes.find((n) => n.code === preferredCode) : null;
      if (pref) el.value = String(pref.id);
      else if (state.nodes[fallbackIdx]) el.value = String(state.nodes[fallbackIdx].id);
    }
  };
  fillNodes('#route-from', 'CITY-SEOUL', 0);
  fillNodes('#route-to', 'CITY-BUSAN', Math.min(2, state.nodes.length - 1));
  fillNodes('#trace-from', 'CITY-SEOUL', 0);
  fillNodes('#trace-to', 'CITY-BUSAN', Math.min(2, state.nodes.length - 1));
  fillNodes('#link-src', 'CITY-CHEONAN', 0);
  fillNodes('#link-dst', 'CITY-ANDONG', Math.min(1, state.nodes.length - 1));
}

function renderEvents() {
  const list = state.events || [];
  $('#events-list').innerHTML = list.length
    ? list
        .map(
          (ev) => `
        <div class="item-card ev-card" data-lng="${ev.faultLng ?? ''}" data-lat="${ev.faultLat ?? ''}">
          <div class="item-head">
            <span class="status-chip ${esc(ev.severity)}">${esc(ev.eventType)}</span>
            <span style="font-size:0.7rem;color:var(--muted);">${formatDateTime(ev.createdAt)}</span>
          </div>
          <p class="item-desc">${esc(ev.message)}</p>
          ${ev.affectedSummary ? `<div class="item-meta"><span>${esc(ev.affectedSummary)}</span></div>` : ''}
        </div>`,
        )
        .join('')
    : '<div class="empty-note">수신된 실시간 이벤트가 없습니다.</div>';

  $('#events-list').querySelectorAll('.ev-card').forEach((card) => {
    card.addEventListener('click', () => {
      const lng = Number(card.dataset.lng);
      const lat = Number(card.dataset.lat);
      if (lng && lat) {
        map.getView().animate({ center: ol.proj.fromLonLat([lng, lat]), zoom: 10.5, duration: 400 });
      }
    });
  });
}

function applySnapshot(snap) {
  state.nodes = snap.nodes || [];
  state.links = snap.links || [];
  state.events = snap.events || [];
  state.auditLogs = snap.auditLogs || state.auditLogs;
  state.routingPaths = snap.routingPaths || state.routingPaths;
  state.stats = snap.stats || {};
  renderKPIs();
  renderMapFeatures();
  renderNodeList();
  renderRoutingList();
  renderAuditLogs();
  syncSelectOptions();
  renderEvents();
}

async function fetchSnapshot() {
  const res = await fetch(`${API_BASE}/snapshot`, { cache: 'no-store' });
  applySnapshot(await res.json());
}

async function changeNodeStatus(id, status) {
  await fetch(`${API_BASE}/nodes/${id}/status`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ status }),
  });
  showToast(`시설물 상태가 ${status}로 변경되었습니다.`);
}

async function deleteNode(id, name) {
  if (!confirm(`[${name}] 시설물과 연결 회선을 삭제하시겠습니까?`)) return;
  await fetch(`${API_BASE}/nodes/${id}`, { method: 'DELETE' });
  if (state.selectedNodeId === id) closeDrawer();
  await fetchSnapshot();
  showToast(`[${name}] 삭제 완료 및 변경 이력에 기록되었습니다.`);
}

async function deleteLink(id) {
  if (!confirm('이 회선을 삭제하시겠습니까?')) return;
  await fetch(`${API_BASE}/links/${id}`, { method: 'DELETE' });
  if (state.selectedLinkId === id) closeDrawer();
  await fetchSnapshot();
  showToast('회선 삭제 완료 및 변경 이력에 기록되었습니다.');
}

async function findShortestRoutes() {
  const fromId = $('#route-from').value;
  const toId = $('#route-to').value;
  if (!fromId || !toId || fromId === toId) {
    showToast('서로 다른 출발·도착 시설물을 선택해 주세요.');
    return;
  }
  const res = await fetch(`${API_BASE}/routes/shortest?fromId=${fromId}&toId=${toId}`);
  const data = await res.json();
  const paths = data.paths || [];
  const box = $('#routes-result');
  if (!paths.length) {
    box.innerHTML = '<div class="empty-note">연결 가능한 경로를 찾지 못했습니다.</div>';
    return;
  }

  box.innerHTML = paths
    .map(
      (p) => `
    <div class="item-card route-card" data-links="${esc((p.linkIds || []).join(','))}">
      <div class="item-head">
        <span class="item-title">#${p.rank} · 총 ${p.totalKm} km (${p.hops} 홉)</span>
        <span class="status-chip ${p.hasFault ? 'DOWN' : 'NORMAL'}">${p.hasFault ? '장애 포함' : '우회 가능'}</span>
      </div>
      <div class="item-meta"><span>최소 가용 대역폭: ${p.minAvailableMbps} Mbps</span></div>
      <p class="item-desc">${esc((p.nodeNames || []).join(' → '))}</p>
    </div>`,
    )
    .join('');

  const highlight = (card) => {
    clearTraceOverlay(true);
    state.selectedRoutingId = null;
    state.backupLinkIds.clear();
    state.routingHopBadges = [];
    box.querySelectorAll('.route-card').forEach((c) => c.classList.remove('selected'));
    card.classList.add('selected');
    state.highlightedLinkIds = new Set(card.dataset.links.split(',').map(Number).filter(Boolean));
    renderMapFeatures();
  };

  box.querySelectorAll('.route-card').forEach((card) => card.addEventListener('click', () => highlight(card)));
  highlight(box.querySelector('.route-card'));
  showToast(`WITH RECURSIVE 최단 경로 ${paths.length}건 탐색 완료`);
}

function connectSSE() {
  const pill = $('#sse-status');
  const setSse = (ok, text) => {
    pill.classList.toggle('off', !ok);
    pill.querySelector('span:last-child').textContent = text;
  };
  const es = new EventSource(`${API_BASE}/stream`);
  es.addEventListener('connected', () => setSse(true, 'SSE 연결'));
  es.addEventListener('monitor-update', (evt) => {
    try { applySnapshot(JSON.parse(evt.data)); } catch {}
  });
  es.addEventListener('diagnostic-result', (evt) => {
    try {
      const tr = JSON.parse(evt.data);
      handleDiagnosticResult(tr);
      if (tr.event) {
        state.events.unshift(tr.event);
        renderEvents();
      }
    } catch {}
  });
  es.onerror = () => setSse(false, 'SSE 재연결...');
}

function switchTab(tab) {
  $$('.tab-btn').forEach((b) => b.classList.toggle('active', b.dataset.tab === tab));
  $$('.tab-body').forEach((p) => p.classList.toggle('active', p.id === `tab-${tab}`));
}

function openCreateNodeMode() {
  switchTab('nodes');
  $('#form-add-link').classList.add('hidden');
  $('#form-add-node').classList.remove('hidden');
  setMapMode('pick-create', '지도에서 신규 시설물을 배치할 위치를 클릭하세요.');
}

function bindEvents() {
  $$('.tab-btn').forEach((b) => b.addEventListener('click', () => switchTab(b.dataset.tab)));
  $$('.sub-tab-btn').forEach((b) => {
    b.addEventListener('click', () => {
      $$('.sub-tab-btn').forEach((x) => x.classList.toggle('active', x === b));
      $$('.subtab-pane').forEach((p) => p.classList.toggle('active', p.id === b.dataset.subtab));
    });
  });

  $('#node-search').addEventListener('input', renderNodeList);
  $('#node-type-filter').addEventListener('change', renderNodeList);
  $('#node-status-filter').addEventListener('change', renderNodeList);
  $('#btn-clear-search').addEventListener('click', () => {
    $('#node-search').value = '';
    $('#node-type-filter').value = 'ALL';
    $('#node-status-filter').value = 'ALL';
    renderNodeList();
  });

  $('#routing-proto-filter').addEventListener('change', renderRoutingList);
  $('#btn-clear-routing').addEventListener('click', clearRoutingOverlay);

  $('#audit-search').addEventListener('input', renderAuditLogs);
  $('#audit-action-filter').addEventListener('change', renderAuditLogs);
  $('#audit-target-filter').addEventListener('change', renderAuditLogs);

  $('#btn-close-drawer').addEventListener('click', closeDrawer);
  $('#btn-clear-radius').addEventListener('click', () => clearMeasurements());

  // Top-left GIS toolbar + Banner cancel button
  $('#tool-add-node').addEventListener('click', openCreateNodeMode);
  $('#tool-measure-dist').addEventListener('click', () => startMeasurement('LineString'));
  $('#tool-measure-area').addEventListener('click', () => startMeasurement('Polygon'));
  $('#tool-radius').addEventListener('click', () => {
    if (state.mapMode === 'radius') {
      clearMeasurements();
    } else {
      const km = (Number($('#radius-km-select').value) || 30000) / 1000;
      setMapMode('radius', `반경 ${km}km 검색: 지도의 기준 지점을 클릭하세요.`);
    }
  });
  $('#tool-clear-measure').addEventListener('click', () => clearMeasurements());
  $('#btn-banner-cancel').addEventListener('click', () => clearMeasurements());
  $('#tool-fit-all').addEventListener('click', fitMapToAllNodes);

  // Basemap & Theme
  $$('.bm-btn').forEach((btn) => btn.addEventListener('click', () => setBasemap(btn.dataset.bm)));
  $('#btn-theme-toggle').addEventListener('click', () => {
    const next = getTheme() === 'dark' ? 'light' : 'dark';
    document.documentElement.setAttribute('data-theme', next);
    try { localStorage.setItem(THEME_KEY, next); } catch {}
    syncThemeUI(true);
    renderMapFeatures();
  });

  // Simulator Controls
  $('#btn-toggle-sim').addEventListener('click', async () => {
    const next = !state.autoSimulation;
    await fetch(`${API_BASE}/monitor/toggle`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ enabled: next }),
    });
    showToast(next ? '자동 실시간 감시 시뮬레이션을 켰습니다.' : '자동 감시 시뮬레이션을 일시 중지했습니다.');
  });
  $('#btn-sim-fault').addEventListener('click', async () => {
    const res = await fetch(`${API_BASE}/monitor/simulate-fault`, { method: 'POST' });
    applySnapshot(await res.json());
    showToast('전국 거점 중 랜덤 지점에 장애/경고를 시뮬레이션했습니다.');
  });
  $('#btn-recover-all').addEventListener('click', async () => {
    const res = await fetch(`${API_BASE}/monitor/recover-all`, { method: 'POST' });
    applySnapshot(await res.json());
    showToast('전국 모든 시설물을 정상 상태로 일괄 복구했습니다.');
  });

  // Add Node & Link Forms
  $('#btn-pick-node').addEventListener('click', openCreateNodeMode);
  $('#btn-cancel-node').addEventListener('click', () => {
    $('#form-add-node').classList.add('hidden');
    setMapMode('normal');
  });
  $('#form-add-node').addEventListener('submit', async (e) => {
    e.preventDefault();
    const payload = {
      name: $('#new-node-name').value.trim(),
      nodeType: $('#new-node-type').value,
      region: $('#new-node-region').value.trim() || '경기 권역',
      ipAddress: $('#new-node-ip').value.trim() || undefined,
      code: $('#new-node-code').value.trim() || undefined,
      longitude: Number($('#new-node-lng').value),
      latitude: Number($('#new-node-lat').value),
      description: $('#new-node-desc').value.trim(),
    };
    const res = await fetch(`${API_BASE}/nodes`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
    });
    const saved = await res.json();
    if (!res.ok) { showToast(saved.error || '시설물 저장 실패'); return; }
    $('#form-add-node').reset();
    $('#form-add-node').classList.add('hidden');
    setMapMode('normal');
    await fetchSnapshot();
    focusNode(saved.id, 11);
    openNodeDetail(saved.id, false);
    showToast(`신규 시설물 [${saved.name}] 생성 완료 및 이력에 기록되었습니다.`);
  });

  $('#btn-toggle-link-form').addEventListener('click', () => {
    $('#form-add-node').classList.add('hidden');
    setMapMode('normal');
    $('#form-add-link').classList.toggle('hidden');
  });
  $('#btn-cancel-link').addEventListener('click', () => $('#form-add-link').classList.add('hidden'));
  $('#form-add-link').addEventListener('submit', async (e) => {
    e.preventDefault();
    const res = await fetch(`${API_BASE}/links`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        sourceNodeId: Number($('#link-src').value),
        targetNodeId: Number($('#link-dst').value),
        name: $('#link-name').value.trim(),
        bandwidthMbps: Number($('#link-bw').value),
      }),
    });
    const data = await res.json();
    if (!res.ok) { showToast(data.error || '회선 생성 실패'); return; }
    $('#form-add-link').reset();
    $('#form-add-link').classList.add('hidden');
    await fetchSnapshot();
    showToast(`회선 생성 완료 (PostGIS 거리 ${data.distanceKm} km)`);
  });

  // Shortest Routes & Traceroute
  $('#btn-find-routes').addEventListener('click', findShortestRoutes);
  $('#btn-clear-route').addEventListener('click', clearRoutingOverlay);
  $('#btn-run-trace').addEventListener('click', () => {
    runTraceroute({
      fromNodeId: Number($('#trace-from').value),
      toNodeId: Number($('#trace-to').value),
      simulateBreak: $('#trace-sim-break').checked,
    });
  });
  $('#btn-clear-trace').addEventListener('click', () => clearTraceOverlay(false));

  // Arch modal & ESC (clears active drawing AND drawn measurements/radius!)
  $('#btn-arch-modal').addEventListener('click', () => $('#arch-modal').classList.remove('hidden'));
  $('#btn-arch-close').addEventListener('click', () => $('#arch-modal').classList.add('hidden'));
  $('#arch-modal').addEventListener('click', (e) => {
    if (e.target.id === 'arch-modal') $('#arch-modal').classList.add('hidden');
  });
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape') {
      if (!$('#arch-modal').classList.contains('hidden')) {
        $('#arch-modal').classList.add('hidden');
        return;
      }
      if (hasAnyMeasurements() || state.mapMode === 'measure-dist' || state.mapMode === 'measure-area' || state.mapMode === 'radius') {
        clearMeasurements(false);
        return;
      }
      if (state.mapMode !== 'normal') {
        setMapMode('normal');
      }
    }
  });
}

async function boot() {
  initMap();
  setBasemap(currentBasemap);
  syncThemeUI(false);
  bindEvents();
  await fetchSnapshot();
  connectSSE();
}

boot();
