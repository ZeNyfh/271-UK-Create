const FORMAT = "ukgeo-hoverpreviews-v1";
const DEFAULT_MANIFEST = "hoverpreviews/hover_manifest.json";
const DEFAULT_ANIMALS_LIST = "animals.txt";
const SELECTED_LAYERS_COOKIE = "ukgeo_hoverpreview_selected_layers";
const SELECTED_LAYERS_COOKIE_MAX_AGE_SECONDS = 60 * 60 * 24 * 365;
const DEFAULT_ANIMALS_TEXT = `
# Built-in fallback used when animals.txt cannot be fetched.
0|none|unknown: —
1|broadleaf_woodland|broadleaf woodland|forest|minecraft:forest|ukgeo:broadleaf_woodland: Deer, Boar, Squirrel, Owl, Fox, Pig
2|conifer_woodland|conifer woodland|taiga|minecraft:taiga|ukgeo:conifer_woodland: Deer, Squirrel, Owl, Wolf
3|arable|arable_and_horticulture|arable and horticulture|farmland|plains|minecraft:plains|ukgeo:arable: Cow, Chicken, Pig, Hedgehog, Fox
4|improved_grassland|improved grassland|pasture|ukgeo:improved_grassland: Cow, Sheep, Chicken, Deer
5|neutral_grassland|neutral grassland|meadow|grassland|minecraft:meadow|ukgeo:neutral_grassland: Cow, Sheep, Rabbit, Deer, Minisheep
6|calcareous_grassland|calcareous grassland|ukgeo:calcareous_grassland: Sheep, Rabbit, Deer, Minisheep
7|acid_grassland|acid grassland|upland grassland|ukgeo:acid_grassland: Sheep, Rabbit, Deer, Minisheep
8|wetland|wetland_bog_fen|wetland/bog/fen|swamp|minecraft:swamp|ukgeo:wetland: Owl, Bat
9|heath|heath_heather|heath/heather|moorland|heathland|ukgeo:heath: Rabbit, Fox, Deer, Boar, Owl, Bison
10|freshwater|river|lake|minecraft:river|ukgeo:freshwater: —
11|urban|urban_suburban|urban/suburban|settlement|ukgeo:urban: Dog, Hedgehog, Chicken, Fox
12|rocky|upland|mountain|stony_peaks|minecraft:stony_peaks|ukgeo:rocky: Sheep, Rabbit, Bat
13|coastal_ocean|ocean|sea|beach|coast|minecraft:ocean|ukgeo:coastal_ocean: —
`;
const START_STATUS = "Mouse wheel zooms. Left/middle drag pans. Right click copies coordinates. Right drag measures distance. Thin blue lines are Strahler order 1–2 headwater streams.";
const DEFAULT_VISIBLE_OVERLAYS = new Set();
const DEFAULT_VISIBLE_ORES = new Set(["coal", "iron", "copper", "zinc", "gold"]);
const MAX_DEVICE_PIXEL_RATIO = 2;
const DECODE_CHUNK_PIXELS = 192;
const MAX_TILE_BITMAPS = 512;
const MAX_SAMPLE_TILES = 192;
const MAX_CONCURRENT_BITMAP_LOADS = 10;
const CHUNK_LOAD_DEBOUNCE_MS = 60;
const DEFAULT_TILE_SIZE = 256;
const SAMPLE_LOAD_PRIORITY = -10000;
const ABSOLUTE_MIN_MAP_ZOOM = 0.01;
const MIN_ZOOM_FROM_FIT_FACTOR = 0.7;
const MAX_DISPLAY_ZOOM_PERCENT = 500;
const WHEEL_DELTA_PER_ZOOM_STEP = 100;
const PINCH_ZOOM_SENSITIVITY = 1.25;
const PINCH_ZOOM_DEADZONE = 0.2;
const PINCH_MIN_DISTANCE = 8;
const SAMPLE_CROP_SIZE = 512;
const DEFAULT_RENDERER_PREFERENCE = "auto";
const FIT_VIEW_PADDING_PX = 72;
const LIVE_WEATHER_REFRESH_MS = 5 * 60 * 1000;
const LIVE_WEATHER_PREFETCH_DELAY_MS = 750;
// Dense grid is fine for radar resampling; forecast API uses the coarser column count.
const LIVE_WEATHER_GRID_COLUMNS = 512;
const LIVE_WEATHER_FORECAST_GRID_COLUMNS = 48;
// Keep live weather work below a frame's budget so the map remains responsive while loading.
const LIVE_WEATHER_SAMPLE_BATCH_POINTS = 512;
const LIVE_WEATHER_RASTER_BATCH_POINTS = 4096;
// Free Open-Meteo 429s hard on 128-location URLs; keep batches small + paced (forecast fallback only).
const LIVE_WEATHER_BATCH_POINTS = 12;
const LIVE_WEATHER_BATCH_DELAY_MS = 900;
const LIVE_WEATHER_MAX_RETRIES = 5;
const LIVE_WEATHER_RETRY_BASE_DELAY_MS = 4000;
const LIVE_WEATHER_RATE_LIMIT_COOLDOWN_MS = 20_000;
const LIVE_WEATHER_PRECIPITATION_MAX_MM = 40;
const LIVE_WEATHER_RAINVIEWER_META_URL = "https://api.rainviewer.com/public/weather-maps.json";
const LIVE_WEATHER_RAINVIEWER_ATTR_URL = "https://www.rainviewer.com/";
const LIVE_WEATHER_RAINVIEWER_TILE_SIZE = 256;
const LIVE_WEATHER_RAINVIEWER_COLOR = 2;
const LIVE_WEATHER_RAINVIEWER_SMOOTH = 1;
/** Mask tiles use snow=1; intensity tiles use snow=0 (dual-fetch). max_tiles is per snow mode. */
const LIVE_WEATHER_RAINVIEWER_SNOW = 1;
const LIVE_WEATHER_RAINVIEWER_MAX_TILES = 48;
const LIVE_WEATHER_RAINVIEWER_MAX_Z = 7;
const LIVE_WEATHER_OPEN_METEO_LAYER_MJS_URL = "https://unpkg.com/@openmeteo/weather-map-layer@0.3.2/dist/index.mjs";
const LIVE_WEATHER_OPEN_METEO_LAYER_SCRIPT_URL = "https://unpkg.com/@openmeteo/weather-map-layer@0.0.19/dist/index.js";
const LIVE_WEATHER_OPEN_METEO_MAP_TILES_BASE_URL = "https://openmeteo.s3.amazonaws.com/data_spatial";
const LIVE_WEATHER_OPEN_METEO_DOMAIN = "ukmo_uk_deterministic_2km";
const LIVE_WEATHER_OPEN_METEO_TIME_STEP = "current_time_1H";
const LIVE_WEATHER_OPEN_METEO_TIME_STEP_FALLBACK = "current_time+1H";
const RenderMath = globalThis.HoverRenderMath || {};
const BACKGROUND_ORE_ATTEMPT_MULTIPLIER = 0.1;
const ORE_AREA_ATTEMPT_MULTIPLIER = 3.0;
// Hover UI displays ore density in player-facing relative density units;
// the raw attempt ratio is 10x larger than the intended displayed multiplier.
const ORE_DISPLAY_MULTIPLIER_DIVISOR = 10.0;
const ORE_ATTEMPT_SETTINGS = {
  coal: { base: 1, maxBonus: 14 },
  iron: { base: 1, maxBonus: 10 },
  copper: { base: 1, maxBonus: 10 },
  zinc: { base: 1, maxBonus: 14 },
  gold: { base: 0, maxBonus: 5 },
  andesite: { base: 0, maxBonus: 18 },
  diorite: { base: 0, maxBonus: 14 },
  granite: { base: 0, maxBonus: 18 },
  ochrum: { base: 0, maxBonus: 14 },
  calcite: { base: 0, maxBonus: 14 },
  scoria: { base: 0, maxBonus: 14 },
  tuff: { base: 0, maxBonus: 16 },
  crimsite: { base: 0, maxBonus: 14 },
  limestone: { base: 0, maxBonus: 16 },
  asurine: { base: 0, maxBonus: 12 },
  veridium: { base: 0, maxBonus: 12 },
  smooth_basalt: { base: 0, maxBonus: 16 },
};

let openMeteoWeatherMapLayerPromise = null;

const elements = {
  loadState: document.querySelector("#load-state"),
  controls: document.querySelector(".controls"),
  layerControls: document.querySelector("#layer-controls"),
  oreControls: document.querySelector("#ore-controls"),
  animalControls: document.querySelector("#animal-controls"),
  viewer: document.querySelector("#viewer"),
  stack: document.querySelector("#map-stack"),
  empty: document.querySelector("#empty-state"),
  status: document.querySelector("#status"),
  zoomIn: document.querySelector("#zoom-in"),
  zoomOut: document.querySelector("#zoom-out"),
  zoomFit: document.querySelector("#zoom-fit"),
  zoomLabel: document.querySelector("#zoom-label"),
  latlonForm: document.querySelector("#latlon-form"),
  latInput: document.querySelector("#lat-input"),
  lonInput: document.querySelector("#lon-input"),
};

const state = {
  manifest: null,
  manifestUrl: null,
  baseUrl: null,
  imageWidth: 0,
  imageHeight: 0,
  zoom: 1,
  offsetX: 0,
  offsetY: 0,
  panPointerId: null,
  panStartX: 0,
  panStartY: 0,
  panOffsetX: 0,
  panOffsetY: 0,
  measurePointerId: null,
  measureStart: null,
  measureMoved: false,
  layers: new Map(),
  layerBitmaps: new Map(),
  layerLoads: new Map(),
  sourceBlobs: new Map(),
  activeLayerBitmapKeys: new Set(),
  bitmapLoadQueue: [],
  activeBitmapLoads: 0,
  pendingLayerLoadRequests: new Map(),
  chunkLoadRequestTimer: 0,
  samples: new Map(),
  sampleLoads: new Map(),
  sampleTiles: new Map(),
  sampleTileLoads: new Map(),
  sampleGeneration: 0,
  animals: new Map(),
  animalsLoaded: false,
  animalsLoading: null,
  animalsLoadError: null,
  measure: null,
  mapCanvas: null,
  mapRenderer: null,
  mapRendererMode: "2d",
  mapRendererFallbackReason: "",
  mapCtx: null,
  layerTextures: new Map(),
  renderRequest: 0,
  chunkRenderRequest: 0,
  wheelZoomDelta: 0,
  wheelZoomPrecise: false,
  touchPointers: new Map(),
  pinchDistance: null,
  pinchCenterX: null,
  pinchCenterY: null,
  pinchStartZoom: null,
  pinchStartImageX: null,
  pinchStartImageY: null,
  lastStatusPoint: null,
  liveWeather: {
    timer: 0,
    loading: false,
    downfall_coverage: null,
    snowfall: null,
  },
  checkboxLayerNames: new Set(),
  persistedSelectedLayerNames: null,
};

elements.zoomIn.addEventListener("click", (event) => stepZoomAroundCentre(1, event.shiftKey));
elements.zoomOut.addEventListener("click", (event) => stepZoomAroundCentre(-1, event.shiftKey));
elements.zoomFit.addEventListener("click", fitView);
elements.zoomLabel.addEventListener("focus", () => elements.zoomLabel.select());
elements.zoomLabel.addEventListener("blur", commitZoomInput);
elements.zoomLabel.addEventListener("change", commitZoomInput);
elements.zoomLabel.addEventListener("keydown", (event) => {
  if (event.key === "Enter") {
    commitZoomInput();
    elements.zoomLabel.blur();
  } else if (event.key === "Escape") {
    updateZoomInput();
    elements.zoomLabel.blur();
  }
});
elements.zoomLabel.addEventListener("wheel", (event) => {
  event.preventDefault();
  stepZoomAroundCentre(event.deltaY < 0 ? 1 : -1, event.shiftKey);
}, { passive: false });
elements.latlonForm.addEventListener("submit", (event) => {
  event.preventDefault();
  goToLatLon();
});

elements.viewer.addEventListener("contextmenu", (event) => event.preventDefault());
elements.viewer.addEventListener("wheel", (event) => {
  event.preventDefault();
  handleWheelZoom(event);
}, { passive: false });

elements.viewer.addEventListener("pointerdown", (event) => {
  if (!state.manifest) return;
  elements.viewer.setPointerCapture(event.pointerId);
  if (event.pointerType === "touch") {
    state.touchPointers.set(event.pointerId, { x: event.clientX, y: event.clientY });
    if (state.touchPointers.size >= 2) {
      beginPinch();
      cancelPointerInteractions();
      event.preventDefault();
      return;
    }
  }
  if (event.button === 0 || event.button === 1) {
    state.panPointerId = event.pointerId;
    state.panStartX = event.clientX;
    state.panStartY = event.clientY;
    state.panOffsetX = state.offsetX;
    state.panOffsetY = state.offsetY;
    elements.viewer.classList.add("dragging");
    event.preventDefault();
    return;
  }
  if (event.button === 2) {
    state.measurePointerId = event.pointerId;
    state.measureStart = sampleFromEvent(event);
    state.measureMoved = false;
    clearMeasurement();
  }
});

elements.viewer.addEventListener("pointermove", (event) => {
  if (!state.manifest) return;
  if (event.pointerType === "touch" && state.touchPointers.has(event.pointerId)) {
    state.touchPointers.set(event.pointerId, { x: event.clientX, y: event.clientY });
    if (state.touchPointers.size >= 2) {
      updatePinchGesture();
      event.preventDefault();
      return;
    }
  }
  if (state.panPointerId === event.pointerId) {
    state.offsetX = state.panOffsetX + event.clientX - state.panStartX;
    state.offsetY = state.panOffsetY + event.clientY - state.panStartY;
    applyTransform();
  } else if (state.measurePointerId === event.pointerId) {
    updateMeasurement(event);
  }
  updateStatus(event);
});

elements.viewer.addEventListener("pointerup", (event) => {
  if (!state.manifest) return;
  if (event.pointerType === "touch") {
    state.touchPointers.delete(event.pointerId);
    if (state.touchPointers.size < 2) resetPinch();
  }
  if (state.panPointerId === event.pointerId) {
    state.panPointerId = null;
    elements.viewer.classList.remove("dragging");
    return;
  }
  if (state.measurePointerId === event.pointerId) {
    updateMeasurement(event);
    if (!state.measureMoved) copyCoordinates(event);
    state.measurePointerId = null;
  }
});

elements.viewer.addEventListener("pointercancel", (event) => {
  if (event.pointerType === "touch") {
    state.touchPointers.delete(event.pointerId);
    if (state.touchPointers.size < 2) resetPinch();
  }
  if (state.panPointerId === event.pointerId) state.panPointerId = null;
  if (state.measurePointerId === event.pointerId) state.measurePointerId = null;
  elements.viewer.classList.remove("dragging");
});

elements.viewer.addEventListener("pointerleave", () => {
  if (!state.manifest) return;
  if (state.touchPointers.size > 0 || state.panPointerId !== null || state.measurePointerId !== null) return;
  state.lastStatusPoint = null;
  setStatus(START_STATUS);
});

window.addEventListener("resize", () => {
  if (state.manifest) applyTransform();
});

loadManifest(defaultManifest()).catch((error) => {
  console.error("[hoverpreview] Viewer initialisation failed", error);
  if (elements.loadState) elements.loadState.textContent = "Preview data not found";
  if (elements.empty) {
    elements.empty.hidden = false;
    const detail = elements.empty.querySelector("[data-load-error]");
    if (detail) detail.textContent = `Error: ${error?.message || String(error)}`;
  }
  setStatus(`No hover preview found at ${defaultManifest()}: ${error.message}`);
});

function defaultManifest() {
  const manifest = new URLSearchParams(location.search).get("manifest");
  if (manifest) return manifest;
  return document.body.dataset.defaultManifest || DEFAULT_MANIFEST;
}

async function loadManifest(url) {
  if (elements.loadState) elements.loadState.textContent = `Loading ${url}...`;
  setStatus(`Loading ${url}...`);
  const response = await fetch(url, { cache: "no-cache" });
  if (!response.ok) throw new Error(`${response.status} ${response.statusText}`);
  const manifest = await response.json();
  if (manifest.format !== FORMAT) throw new Error(`Unsupported hover preview format: ${manifest.format || "missing"}`);

  state.manifest = manifest;
  state.manifestUrl = new URL(url, location.href);
  state.baseUrl = new URL(".", state.manifestUrl);
  state.imageWidth = Number(manifest.image_width);
  state.imageHeight = Number(manifest.image_height);
  state.layers.clear();
  state.checkboxLayerNames.clear();
  state.persistedSelectedLayerNames = readSelectedLayersCookie();
  state.animals.clear();
  state.animalsLoaded = false;
  state.animalsLoading = null;
  state.animalsLoadError = null;
  resetLiveWeatherState();
  clearBitmapCaches();
  destroyMapRenderer();
  clearMeasurement();
  elements.stack.replaceChildren();
  elements.layerControls.replaceChildren();
  elements.oreControls.replaceChildren();
  elements.animalControls?.replaceChildren();

  state.mapCanvas = document.createElement("canvas");
  state.mapCanvas.className = "map-canvas";
  elements.stack.append(state.mapCanvas);
  setupMapRenderer(state.mapCanvas, manifest);

  let liveWeatherConfig = null;
  try {
    liveWeatherConfig = resolveLiveWeatherConfig(manifest);
  } catch (error) {
    console.warn("[hoverpreview] Live weather metadata could not be derived; continuing without weather overlays", error);
  }
  if (liveWeatherConfig) manifest.live_weather = liveWeatherConfig;

  for (const layer of manifest.layers || []) {
    addLayer(layer);
  }
  installLiveWeatherLayers(manifest);
  startRestoredLayerLoads();

  elements.empty.hidden = true;
  fitView();
  if (elements.loadState) {
    const staticCount = (manifest.layers || []).length;
    const liveCount = manifest.live_weather ? 2 : 0;
    const suffix = state.mapRendererMode === "webgl" ? " · WebGL" : state.mapRendererFallbackReason ? " · 2D fallback" : " · 2D";
    elements.loadState.textContent = `Loaded ${staticCount + liveCount} layers${suffix}`;
  }
  setStatus(START_STATUS);
}

function rendererPreferenceForManifest(manifest) {
  const queryRenderer = new URLSearchParams(location.search).get("renderer");
  return normalizeRendererPreference(queryRenderer || manifest?.viewer?.renderer_preference || DEFAULT_RENDERER_PREFERENCE);
}

function normalizeRendererPreference(value) {
  const text = String(value || DEFAULT_RENDERER_PREFERENCE).trim().toLowerCase();
  if (text === "canvas") return "2d";
  if (text === "webgl" || text === "2d") return text;
  return DEFAULT_RENDERER_PREFERENCE;
}

function setupMapRenderer(canvas, manifest) {
  state.mapRendererFallbackReason = "";
  const preference = rendererPreferenceForManifest(manifest);
  if (preference !== "2d") {
    try {
      const renderer = createWebGlRenderer(canvas);
      if (renderer) {
        state.mapRenderer = renderer;
        state.mapRendererMode = "webgl";
        state.mapCtx = null;
        return;
      }
      state.mapRendererFallbackReason = "webgl-unavailable";
    } catch (error) {
      console.warn("[hoverpreview] WebGL renderer setup failed, falling back to 2D", error);
      state.mapRendererFallbackReason = error?.message || "webgl-unavailable";
    }
  }
  createCanvasRenderer(canvas);
}

function createCanvasRenderer(canvas) {
  const ctx = canvas.getContext("2d", { alpha: false });
  if (!ctx) throw new Error("2D canvas context unavailable");
  ctx.imageSmoothingEnabled = true;
  state.mapRenderer = { mode: "2d", canvas, ctx };
  state.mapRendererMode = "2d";
  state.mapCtx = ctx;
}

function createWebGlRenderer(canvas) {
  const options = { alpha: false, antialias: true, premultipliedAlpha: false, preserveDrawingBuffer: false };
  const gl = canvas.getContext("webgl2", options) || canvas.getContext("webgl", options) || canvas.getContext("experimental-webgl", options);
  if (!gl) return null;

  const vertexShader = compileShader(gl, gl.VERTEX_SHADER, `
    attribute vec2 a_position;
    attribute vec2 a_texCoord;
    uniform vec2 u_resolution;
    varying vec2 v_texCoord;
    void main() {
      vec2 zeroToOne = a_position / u_resolution;
      vec2 clipSpace = zeroToOne * 2.0 - 1.0;
      gl_Position = vec4(clipSpace * vec2(1.0, -1.0), 0.0, 1.0);
      v_texCoord = a_texCoord;
    }
  `);
  const fragmentShader = compileShader(gl, gl.FRAGMENT_SHADER, `
    precision mediump float;
    uniform sampler2D u_texture;
    varying vec2 v_texCoord;
    void main() {
      gl_FragColor = texture2D(u_texture, v_texCoord);
    }
  `);
  const program = createShaderProgram(gl, vertexShader, fragmentShader);
  const buffer = gl.createBuffer();
  if (!buffer) throw new Error("Failed to create WebGL buffer");

  gl.useProgram(program);
  gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
  gl.enable(gl.BLEND);
  gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
  gl.disable(gl.DEPTH_TEST);
  gl.disable(gl.DITHER);
  gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
  if ("UNPACK_COLORSPACE_CONVERSION_WEBGL" in gl) {
    gl.pixelStorei(gl.UNPACK_COLORSPACE_CONVERSION_WEBGL, gl.NONE);
  }

  return {
    mode: "webgl",
    canvas,
    gl,
    program,
    vertexShader,
    fragmentShader,
    buffer,
    positionLocation: gl.getAttribLocation(program, "a_position"),
    texCoordLocation: gl.getAttribLocation(program, "a_texCoord"),
    resolutionLocation: gl.getUniformLocation(program, "u_resolution"),
    textureLocation: gl.getUniformLocation(program, "u_texture"),
  };
}

function compileShader(gl, type, source) {
  const shader = gl.createShader(type);
  if (!shader) throw new Error("Failed to create WebGL shader");
  gl.shaderSource(shader, source);
  gl.compileShader(shader);
  if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS)) {
    const message = gl.getShaderInfoLog(shader) || "unknown shader error";
    gl.deleteShader(shader);
    throw new Error(message);
  }
  return shader;
}

function createShaderProgram(gl, vertexShader, fragmentShader) {
  const program = gl.createProgram();
  if (!program) throw new Error("Failed to create WebGL program");
  gl.attachShader(program, vertexShader);
  gl.attachShader(program, fragmentShader);
  gl.linkProgram(program);
  if (!gl.getProgramParameter(program, gl.LINK_STATUS)) {
    const message = gl.getProgramInfoLog(program) || "unknown program link error";
    gl.deleteProgram(program);
    throw new Error(message);
  }
  return program;
}

function destroyMapRenderer({ keepCanvas = false } = {}) {
  releaseAllLayerTextures();
  const renderer = state.mapRenderer;
  if (renderer?.mode === "webgl" && renderer.gl) {
    const gl = renderer.gl;
    if (renderer.buffer) gl.deleteBuffer(renderer.buffer);
    if (renderer.program) gl.deleteProgram(renderer.program);
    if (renderer.vertexShader) gl.deleteShader(renderer.vertexShader);
    if (renderer.fragmentShader) gl.deleteShader(renderer.fragmentShader);
  }
  state.mapRenderer = null;
  state.mapRendererMode = "2d";
  state.mapCtx = null;
  if (!keepCanvas) state.mapCanvas = null;
}

function replaceWithCanvasRenderer() {
  const previousCanvas = state.mapCanvas;
  if (!previousCanvas) throw new Error("Map canvas unavailable");

  destroyMapRenderer({ keepCanvas: true });
  const canvas = document.createElement("canvas");
  canvas.className = previousCanvas.className || "map-canvas";
  previousCanvas.replaceWith(canvas);
  state.mapCanvas = canvas;
  createCanvasRenderer(canvas);
}

function fallbackToCanvasRenderer(error) {
  if (!state.mapCanvas) return;
  console.warn("[hoverpreview] Falling back to 2D renderer", error);
  state.mapRendererFallbackReason = error?.message || String(error || "webgl-runtime-failure");
  replaceWithCanvasRenderer();
  if (elements.loadState && state.manifest) {
    elements.loadState.textContent = `Loaded ${(state.manifest.layers || []).length} layers · 2D fallback`;
  }
}

function addLayer(layer) {
  const enabled = isLayerSelected(layer);
  state.layers.set(layer.name, { layer, enabled });
  if (layer.name === "biome_regions") return;
  const controls = layer.kind === "ore"
    ? elements.oreControls
    : layer.kind === "animal"
      ? elements.animalControls
      : elements.layerControls;
  if (!controls) {
    console.warn("[hoverpreview] Missing layer control container for layer", layer.name, layer.kind);
    return;
  }
  state.checkboxLayerNames.add(layer.name);
  controls.append(toggleFor(layer, enabled));
}

function installLiveWeatherLayers(manifest) {
  if (!manifest?.live_weather?.grid?.latitudes?.length) return;
  addLayer({
    name: "downfall_coverage",
    kind: "weather-live",
    label: "Radar / rain",
    value_format: "precipitation_mm",
    live_weather_metric: "downfall_coverage",
  });
  addLayer({
    name: "snowfall",
    kind: "weather-live",
    label: "Radar / snow",
    value_format: "precipitation_mm",
    live_weather_metric: "snowfall",
  });
  ensureRainViewerAttribution();
}

function ensureRainViewerAttribution() {
  if (document.querySelector(".rainviewer-attr")) return;
  const host = elements.layerControls?.parentElement || elements.controls;
  if (!host) return;
  const link = document.createElement("a");
  link.className = "rainviewer-attr";
  link.href = LIVE_WEATHER_RAINVIEWER_ATTR_URL;
  link.target = "_blank";
  link.rel = "noopener noreferrer";
  link.textContent = "Radar © RainViewer";
  host.append(link);
}

function resolveLiveWeatherConfig(manifest) {
  const configured = manifest?.live_weather;
  if (configured?.grid?.latitudes?.length && configured?.grid?.longitudes?.length) {
    return normalizeLiveWeatherConfig({
      ...configured,
      grid: bestLiveWeatherGrid(manifest, configured.grid),
    });
  }

  const grid = buildLiveWeatherGrid(manifest, LIVE_WEATHER_GRID_COLUMNS);
  if (!grid) return null;
  return normalizeLiveWeatherConfig({
    provider: "RainViewer",
    metrics: {
      downfall_coverage: { unit: "mm", source: "rainviewer.radar" },
      snowfall: { unit: "mm", source: "rainviewer.radar" },
    },
    grid,
  });
}

function normalizeLiveWeatherConfig(config) {
  const tileProvider = config?.tile_provider || {};
  const kind = String(tileProvider.kind || "rainviewer").trim() || "rainviewer";
  return {
    ...config,
    provider: config?.provider || "RainViewer",
    tile_provider: {
      kind,
      meta_url: tileProvider.meta_url || LIVE_WEATHER_RAINVIEWER_META_URL,
      size: Number(tileProvider.size) || LIVE_WEATHER_RAINVIEWER_TILE_SIZE,
      color: Number.isFinite(Number(tileProvider.color)) ? Number(tileProvider.color) : LIVE_WEATHER_RAINVIEWER_COLOR,
      smooth: Number.isFinite(Number(tileProvider.smooth)) ? Number(tileProvider.smooth) : LIVE_WEATHER_RAINVIEWER_SMOOTH,
      snow: Number.isFinite(Number(tileProvider.snow)) ? Number(tileProvider.snow) : LIVE_WEATHER_RAINVIEWER_SNOW,
      max_tiles: Number(tileProvider.max_tiles) || LIVE_WEATHER_RAINVIEWER_MAX_TILES,
      // Open-Meteo fields kept only for optional forecast soft-fallback / legacy manifests.
      mjs_url: tileProvider.mjs_url || LIVE_WEATHER_OPEN_METEO_LAYER_MJS_URL,
      script_url: tileProvider.script_url || LIVE_WEATHER_OPEN_METEO_LAYER_SCRIPT_URL,
      data_base_url: tileProvider.data_base_url || LIVE_WEATHER_OPEN_METEO_MAP_TILES_BASE_URL,
      domain: tileProvider.domain || LIVE_WEATHER_OPEN_METEO_DOMAIN,
      time_step: tileProvider.time_step || LIVE_WEATHER_OPEN_METEO_TIME_STEP,
      variables: {
        downfall_coverage: tileProvider.variables?.downfall_coverage || "precipitation",
        snowfall: tileProvider.variables?.snowfall || "snowfall",
      },
    },
    api_base_url: config?.api_base_url || "https://api.open-meteo.com/v1/forecast",
    weather_model: config?.weather_model || "auto",
    batch_points: config?.batch_points || LIVE_WEATHER_BATCH_POINTS,
    prefer_rainviewer: config?.prefer_rainviewer !== false,
    prefer_forecast_api: config?.prefer_forecast_api === true,
    forecast_api_fallback: config?.forecast_api_fallback !== false,
  };
}

function bestLiveWeatherGrid(manifest, configuredGrid) {
  const configuredColumns = Number(configuredGrid?.columns);
  const configuredRows = Number(configuredGrid?.rows);
  const configuredCount = Array.isArray(configuredGrid?.latitudes) ? configuredGrid.latitudes.length : 0;
  if (
    Number.isFinite(configuredColumns)
    && configuredColumns >= LIVE_WEATHER_GRID_COLUMNS
    && Number.isFinite(configuredRows)
    && configuredRows >= 2
    && configuredCount === configuredColumns * configuredRows
  ) {
    return configuredGrid;
  }
  return buildLiveWeatherGrid(manifest, LIVE_WEATHER_GRID_COLUMNS) || configuredGrid;
}

function buildLiveWeatherGrid(manifest, requestedColumns) {
  const world = manifest?.world || {};
  const geo = manifest?.georeferencing || {};
  const values = [world.width, world.depth, geo.bng_min_easting, geo.bng_max_easting, geo.bng_min_northing, geo.bng_max_northing];
  if (values.some((value) => !Number.isFinite(Number(value)))) return null;
  if (geo.crs && String(geo.crs).toUpperCase() !== "EPSG:27700") return null;

  const width = Number(world.width);
  const depth = Number(world.depth);
  if (width <= 0 || depth <= 0) return null;
  const columns = Math.max(2, Math.round(Number(requestedColumns) || LIVE_WEATHER_GRID_COLUMNS));
  const rows = Math.max(2, Math.round(columns * depth / width));
  const latitudes = [];
  const longitudes = [];
  for (let row = 0; row < rows; row += 1) {
    const dataZ = rows === 1 ? 0.5 : 0.5 + row * (depth - 1) / (rows - 1);
    const northing = Number(geo.bng_max_northing) - dataZ * (Number(geo.bng_max_northing) - Number(geo.bng_min_northing)) / Math.max(1, depth);
    for (let column = 0; column < columns; column += 1) {
      const dataX = columns === 1 ? 0.5 : 0.5 + column * (width - 1) / (columns - 1);
      const easting = Number(geo.bng_min_easting) + dataX * (Number(geo.bng_max_easting) - Number(geo.bng_min_easting)) / Math.max(1, width);
      const point = britishNationalGridToWgs84(easting, northing);
      latitudes.push(point.lat);
      longitudes.push(point.lon);
    }
  }
  return { rows, columns, latitudes, longitudes };
}

function isLayerVisibleByDefault(layer) {
  if (layer.kind === "base") return true;
  if (layer.kind === "ore") return DEFAULT_VISIBLE_ORES.has(layer.ore || labelFor(layer.name));
  if (layer.kind === "animal") return false;
  if (layer.kind === "weather-live") return false;
  return DEFAULT_VISIBLE_OVERLAYS.has(layer.name);
}

function isLayerSelected(layer) {
  if (state.persistedSelectedLayerNames instanceof Set) return state.persistedSelectedLayerNames.has(layer.name);
  return isLayerVisibleByDefault(layer);
}

function readSelectedLayersCookie() {
  const value = readCookie(SELECTED_LAYERS_COOKIE);
  if (value === null) return null;
  try {
    const parsed = JSON.parse(value);
    if (!Array.isArray(parsed)) return null;
    return new Set(parsed.filter((name) => typeof name === "string" && name.length > 0));
  } catch {
    return null;
  }
}

function readCookie(name) {
  const prefix = `${name}=`;
  for (const part of document.cookie.split(";")) {
    const cookie = part.trim();
    if (!cookie.startsWith(prefix)) continue;
    try {
      return decodeURIComponent(cookie.slice(prefix.length));
    } catch {
      return null;
    }
  }
  return null;
}

function persistSelectedLayerCookie() {
  const selectedLayers = new Set();
  for (const layerName of state.checkboxLayerNames) {
    if (state.layers.get(layerName)?.enabled) selectedLayers.add(layerName);
  }
  state.persistedSelectedLayerNames = selectedLayers;
  const value = encodeURIComponent(JSON.stringify([...selectedLayers].sort()));
  const secure = location.protocol === "https:" ? "; Secure" : "";
  document.cookie = `${SELECTED_LAYERS_COOKIE}=${value}; Max-Age=${SELECTED_LAYERS_COOKIE_MAX_AGE_SECONDS}; Path=/; SameSite=Lax${secure}`;
}

function toggleFor(layer, checked) {
  const label = document.createElement("label");
  label.className = "layer-toggle";
  const input = document.createElement("input");
  input.type = "checkbox";
  input.checked = checked;
  input.addEventListener("change", () => {
    const entry = state.layers.get(layer.name);
    if (!entry) return;
    entry.enabled = input.checked;
    persistSelectedLayerCookie();
    if (input.checked && layer.kind === "weather-live" && !state.liveWeather[layer.live_weather_metric]) {
      if (state.mapRendererMode !== "2d") {
        state.mapRendererFallbackReason = "live-weather-2d";
        replaceWithCanvasRenderer();
      }
      fetchLiveWeather(state.manifest).catch((error) => {
        console.warn("[hoverpreview] Live weather fetch failed", error);
        refreshStatus();
      });
    }
    if (input.checked && layer.kind === "animal") {
      ensureAnimalsListLoaded(state.manifest).catch(() => undefined);
    }
    if (!input.checked) {
      releaseLayerBitmaps(layer.name);
      releaseSample(layer.name);
      releasePendingLayerRequests(layer.name);
      if (layer.kind === "weather-live") stopLiveWeatherRefreshIfUnused();
    }
    scheduleRender();
    refreshStatus();
  });
  const name = document.createElement("span");
  name.textContent = layer.label || layer.ore || labelFor(layer.name);
  label.append(input, name);
  return label;
}

function startRestoredLayerLoads() {
  if (hasEnabledLiveWeatherLayer()) {
    if (state.mapRendererMode !== "2d") {
      state.mapRendererFallbackReason = "live-weather-2d";
      replaceWithCanvasRenderer();
    }
    fetchLiveWeather(state.manifest).catch((error) => {
      console.warn("[hoverpreview] Live weather fetch failed", error);
      refreshStatus();
    });
  }
  if (hasEnabledAnimalLayer()) {
    ensureAnimalsListLoaded(state.manifest).catch(() => undefined);
  }
}

function labelFor(name) {
  return name.replace(/^ore:/, "").replaceAll("_", " ");
}

function chooseMip(layer) {
  const mips = layer.mips || [{ factor: 1, file: layer.file, width: state.imageWidth, height: state.imageHeight }];
  const idealFactor = Math.max(1, Math.floor(1 / Math.max(state.zoom, 0.001)));
  let chosen = mips[0];
  for (const mip of mips) {
    if (Number(mip.factor) <= idealFactor) chosen = mip;
  }
  return chosen;
}

function layerUrl(layer, mip) {
  return assetUrl(mip.file || layer.file);
}

function layerCacheKey(layer, mip) {
  return `${layer.name}\n${Number(mip.factor) || 1}\n${mip.file || layer.file}`;
}

function layerRegionCacheKey(layer, mip, region) {
  return `${layerCacheKey(layer, mip)}\n${region.left},${region.top},${region.right},${region.bottom}`;
}

function layerRegionUrl(layer, mip, region) {
  if (mip.tiles && region.tileX !== undefined && region.tileY !== undefined) {
    return assetUrl(
      String(mip.tiles.template).replace("{x}", String(region.tileX)).replace("{y}", String(region.tileY)),
    );
  }
  return layerUrl(layer, mip);
}

function assetUrl(path) {
  const url = new URL(path, state.baseUrl || location.href);
  const cacheBuster = String(state.manifest?.generation?.cache_buster || "").trim();
  if (cacheBuster) url.searchParams.set("v", cacheBuster);
  return url.href;
}

function fitView() {
  if (!state.manifest) return;
  const rect = elements.viewer.getBoundingClientRect();
  const bounds = viewerFitBounds();
  const boundsWidth = Math.max(1, bounds.right - bounds.left);
  const boundsHeight = Math.max(1, bounds.bottom - bounds.top);
  state.zoom = clampZoom(fitZoomToViewport(rect.width, rect.height, boundsWidth, boundsHeight));
  state.offsetX = rect.width / 2 - ((bounds.left + bounds.right) / 2) * state.zoom;
  state.offsetY = rect.height / 2 - ((bounds.top + bounds.bottom) / 2) * state.zoom;
  applyTransform();
  updateZoomInput();
}

function stepZoomAroundCentre(direction, precise) {
  const rect = elements.viewer.getBoundingClientRect();
  stepZoomAt(rect.left + rect.width / 2, rect.top + rect.height / 2, direction, precise);
}

function cancelPointerInteractions() {
  state.panPointerId = null;
  state.measurePointerId = null;
  state.measureMoved = false;
  elements.viewer.classList.remove("dragging");
  clearMeasurement();
}

function beginPinch() {
  const gesture = pinchGesture();
  if (!gesture || gesture.distance < PINCH_MIN_DISTANCE) return;

  const rect = elements.viewer.getBoundingClientRect();

  state.pinchDistance = gesture.distance;
  state.pinchCenterX = gesture.centerX;
  state.pinchCenterY = gesture.centerY;

  state.pinchStartZoom = state.zoom;
  state.pinchStartImageX = (gesture.centerX - rect.left - state.offsetX) / state.zoom;
  state.pinchStartImageY = (gesture.centerY - rect.top - state.offsetY) / state.zoom;
}

function updatePinchGesture() {
  const gesture = pinchGesture();
  if (!gesture) return;

  if (state.pinchDistance === null || state.pinchStartZoom === null) {
    beginPinch();
    return;
  }

  const rect = elements.viewer.getBoundingClientRect();

  const rawRatio = gesture.distance / Math.max(PINCH_MIN_DISTANCE, state.pinchDistance);

  const distanceFromNeutral = Math.abs(rawRatio - 1);
  const direction = rawRatio >= 1 ? 1 : -1;

  let effectiveRatio = 1;

  if (distanceFromNeutral > PINCH_ZOOM_DEADZONE) {
    const adjustedDistance = distanceFromNeutral - PINCH_ZOOM_DEADZONE;
    effectiveRatio = 1 + direction * adjustedDistance;
  }

  const zoomRatio = Math.pow(effectiveRatio, PINCH_ZOOM_SENSITIVITY);

  state.zoom = clampZoom(state.pinchStartZoom * zoomRatio);

  state.offsetX = gesture.centerX - rect.left - state.pinchStartImageX * state.zoom;
  state.offsetY = gesture.centerY - rect.top - state.pinchStartImageY * state.zoom;

  state.pinchCenterX = gesture.centerX;
  state.pinchCenterY = gesture.centerY;

  applyTransform();
}

function resetPinch() {
  state.pinchDistance = null;
  state.pinchCenterX = null;
  state.pinchCenterY = null;
  state.pinchStartZoom = null;
  state.pinchStartImageX = null;
  state.pinchStartImageY = null;
}

function pinchGesture() {
  const points = Array.from(state.touchPointers.values());
  if (points.length < 2) return null;
  const [a, b] = points;
  return {
    distance: Math.hypot(a.x - b.x, a.y - b.y),
    centerX: (a.x + b.x) / 2,
    centerY: (a.y + b.y) / 2,
  };
}

function handleWheelZoom(event) {
  if (!state.manifest) return;
  if (state.wheelZoomPrecise !== event.shiftKey) {
    state.wheelZoomDelta = 0;
    state.wheelZoomPrecise = event.shiftKey;
  }
  const modeMultiplier = event.deltaMode === WheelEvent.DOM_DELTA_PAGE ? 800 : event.deltaMode === WheelEvent.DOM_DELTA_LINE ? 16 : 1;
  state.wheelZoomDelta += event.deltaY * modeMultiplier;
  if (Math.abs(state.wheelZoomDelta) < WHEEL_DELTA_PER_ZOOM_STEP) return;
  const direction = state.wheelZoomDelta < 0 ? 1 : -1;
  state.wheelZoomDelta = 0;
  stepZoomAt(event.clientX, event.clientY, direction, event.shiftKey);
}

function stepZoomAt(clientX, clientY, direction, precise) {
  const current = displayZoomPercent();
  setDisplayZoomAt(nextZoomPercent(current, direction, precise), clientX, clientY);
}

function nextZoomPercent(percent, direction, precise) {
  if (precise) return percent + direction;
  if (direction > 0) {
    if (percent < 100) return Math.min(100, Math.floor(percent / 10) * 10 + 10);
    return Math.floor(percent / 50) * 50 + 50;
  }
  if (percent > 100) return Math.max(100, Math.ceil(percent / 50) * 50 - 50);
  return Math.ceil(percent / 10) * 10 - 10;
}

function setDisplayZoomAt(percent, clientX, clientY) {
  if (!state.manifest) return;
  const rect = elements.viewer.getBoundingClientRect();
  const before = screenToImage(clientX, clientY);
  state.zoom = zoomForDisplayPercent(percent);
  state.offsetX = clientX - rect.left - before.x * state.zoom;
  state.offsetY = clientY - rect.top - before.y * state.zoom;
  applyTransform();
  updateZoomInput();
}

function clampZoom(zoom) {
  return Math.max(minimumMapZoom(), Math.min(maximumMapZoom(), zoom));
}

function minimumMapZoom() {
  if (!state.manifest || !state.imageWidth || !state.imageHeight) return ABSOLUTE_MIN_MAP_ZOOM;
  const rect = elements.viewer.getBoundingClientRect();
  const bounds = viewerFitBounds();
  const boundsWidth = Math.max(1, bounds.right - bounds.left);
  const boundsHeight = Math.max(1, bounds.bottom - bounds.top);
  const fitZoom = fitZoomToViewport(rect.width, rect.height, boundsWidth, boundsHeight);
  return Math.max(ABSOLUTE_MIN_MAP_ZOOM, fitZoom * MIN_ZOOM_FROM_FIT_FACTOR);
}

function maximumMapZoom() {
  return minimumMapZoom() + MAX_DISPLAY_ZOOM_PERCENT / 100;
}

function fitZoomToViewport(viewportWidth, viewportHeight, imageWidth, imageHeight) {
  if (typeof RenderMath.fitZoom === "function") {
    return RenderMath.fitZoom(viewportWidth, viewportHeight, imageWidth, imageHeight, FIT_VIEW_PADDING_PX);
  }
  return Math.min(1, Math.max(1, viewportWidth - FIT_VIEW_PADDING_PX * 2) / imageWidth, Math.max(1, viewportHeight - FIT_VIEW_PADDING_PX * 2) / imageHeight);
}

function clampAxisOffset(offset, viewportSize, scaledImageSize) {
  if (typeof RenderMath.clampAxisOffset === "function") {
    return RenderMath.clampAxisOffset(offset, viewportSize, scaledImageSize);
  }
  const minOffset = Math.min(0, viewportSize - scaledImageSize);
  const maxOffset = Math.max(0, viewportSize - scaledImageSize);
  return Math.min(maxOffset, Math.max(minOffset, offset));
}

function viewerFitBounds() {
  return { left: 0, top: 0, right: state.imageWidth, bottom: state.imageHeight };
}

function heightDataBounds() {
  const bounds = state.manifest?.content_bounds?.height;
  if (!bounds) return null;
  const left = Math.max(0, Math.min(state.imageWidth, Number(bounds.left) || 0));
  const top = Math.max(0, Math.min(state.imageHeight, Number(bounds.top) || 0));
  const right = Math.max(left + 1, Math.min(state.imageWidth, Number(bounds.right) || state.imageWidth));
  const bottom = Math.max(top + 1, Math.min(state.imageHeight, Number(bounds.bottom) || state.imageHeight));
  return { left, top, right, bottom };
}

function isInsideHeightDataBounds(imageX, imageY) {
  const bounds = heightDataBounds();
  if (!bounds) return true;
  return imageX >= bounds.left && imageY >= bounds.top && imageX < bounds.right && imageY < bounds.bottom;
}

function displayZoomPercent() {
  const minZoom = minimumMapZoom();
  return Math.max(0, Math.min(MAX_DISPLAY_ZOOM_PERCENT, Math.round((state.zoom - minZoom) * 100)));
}

function zoomForDisplayPercent(percent) {
  const cleanPercent = Number.isFinite(percent) ? percent : displayZoomPercent();
  return clampZoom(minimumMapZoom() + Math.max(0, Math.min(MAX_DISPLAY_ZOOM_PERCENT, cleanPercent)) / 100);
}

function commitZoomInput() {
  const value = parseZoomPercent(elements.zoomLabel.value);
  const rect = elements.viewer.getBoundingClientRect();
  setDisplayZoomAt(value, rect.left + rect.width / 2, rect.top + rect.height / 2);
}

function parseZoomPercent(value) {
  const parsed = Number.parseFloat(String(value).replace("%", "").trim());
  if (!Number.isFinite(parsed)) return displayZoomPercent();
  return Math.max(0, Math.min(MAX_DISPLAY_ZOOM_PERCENT, Math.round(parsed)));
}

function updateZoomInput() {
  elements.zoomLabel.value = `${displayZoomPercent()}%`;
}

function goToLatLon() {
  if (!state.manifest) return;
  const lon = Number.parseFloat(elements.lonInput.value);
  const lat = Number.parseFloat(elements.latInput.value);
  if (!Number.isFinite(lon) || !Number.isFinite(lat)) {
    setStatus("Enter longitude and latitude as decimal degrees.");
    return;
  }
  const bng = wgs84ToBritishNationalGrid(lat, lon);
  const image = bngToImage(bng.easting, bng.northing);
  if (!image) {
    setStatus("This preview does not include BNG georeferencing.");
    return;
  }
  centerImagePoint(image.x, image.y);
  const point = statusPointFromImage(image.x, image.y);
  setStatus(`Centered on lon ${lon.toFixed(6)}, lat ${lat.toFixed(6)} | BNG E ${bng.easting.toFixed(0)}, N ${bng.northing.toFixed(0)} | Minecraft x ${point.minecraftX}, z ${point.minecraftZ}`);
}

function centerImagePoint(imageX, imageY) {
  const rect = elements.viewer.getBoundingClientRect();
  state.offsetX = rect.width / 2 - imageX * state.zoom;
  state.offsetY = rect.height / 2 - imageY * state.zoom;
  applyTransform();
}

function bngToImage(easting, northing) {
  const geo = state.manifest.georeferencing || {};
  const world = state.manifest.world || {};
  const required = [geo.bng_min_easting, geo.bng_max_easting, geo.bng_min_northing, geo.bng_max_northing, world.width, world.depth];
  if (required.some((value) => value === undefined)) return null;
  const dataX = (easting - Number(geo.bng_min_easting)) * Number(world.width) / (Number(geo.bng_max_easting) - Number(geo.bng_min_easting)) - 0.5;
  const dataZ = (Number(geo.bng_max_northing) - northing) * Number(world.depth) / (Number(geo.bng_max_northing) - Number(geo.bng_min_northing)) - 0.5;
  const scale = Number(state.manifest.scale || 1);
  return { x: dataX / scale, y: dataZ / scale };
}

function wgs84ToBritishNationalGrid(latDeg, lonDeg) {
  const wgs84 = latLonToCartesian(latDeg, lonDeg, 6378137.0, 6356752.3141);
  const osgb36 = helmertTransformWgs84ToOsgb36(wgs84);
  const latLon = cartesianToLatLon(osgb36.x, osgb36.y, osgb36.z, 6377563.396, 6356256.909);
  return osgb36LatLonToBng(latLon.lat, latLon.lon);
}

function britishNationalGridToWgs84(easting, northing) {
  const osgb36LatLon = bngToOsgb36LatLon(easting, northing);
  const osgb36 = latLonToCartesian(
    radiansToDegrees(osgb36LatLon.lat),
    radiansToDegrees(osgb36LatLon.lon),
    6377563.396,
    6356256.909,
  );
  const wgs84 = helmertTransformOsgb36ToWgs84(osgb36);
  const latLon = cartesianToLatLon(wgs84.x, wgs84.y, wgs84.z, 6378137.0, 6356752.3141);
  return { lat: radiansToDegrees(latLon.lat), lon: radiansToDegrees(latLon.lon) };
}

function bngToOsgb36LatLon(easting, northing) {
  const a = 6377563.396;
  const b = 6356256.909;
  const f0 = 0.9996012717;
  const lat0 = degreesToRadians(49);
  const lon0 = degreesToRadians(-2);
  const n0 = -100000;
  const e0 = 400000;
  const e2 = 1 - (b * b) / (a * a);
  const n = (a - b) / (a + b);
  let lat = lat0;
  let meridionalArc = 0;
  do {
    lat = (Number(northing) - n0 - meridionalArc) / (a * f0) + lat;
    meridionalArc = b * f0 * (
      (1 + n + 1.25 * n ** 2 + 1.25 * n ** 3) * (lat - lat0)
      - (3 * n + 3 * n ** 2 + 2.625 * n ** 3) * Math.sin(lat - lat0) * Math.cos(lat + lat0)
      + (1.875 * n ** 2 + 1.875 * n ** 3) * Math.sin(2 * (lat - lat0)) * Math.cos(2 * (lat + lat0))
      - (35 / 24) * n ** 3 * Math.sin(3 * (lat - lat0)) * Math.cos(3 * (lat + lat0))
    );
  } while (Math.abs(Number(northing) - n0 - meridionalArc) >= 0.00001);

  const sinLat = Math.sin(lat);
  const cosLat = Math.cos(lat);
  const tanLat = Math.tan(lat);
  const nu = a * f0 / Math.sqrt(1 - e2 * sinLat ** 2);
  const rho = a * f0 * (1 - e2) / ((1 - e2 * sinLat ** 2) ** 1.5);
  const eta2 = nu / rho - 1;
  const dE = Number(easting) - e0;
  const vii = tanLat / (2 * rho * nu);
  const viii = tanLat / (24 * rho * nu ** 3) * (5 + 3 * tanLat ** 2 + eta2 - 9 * tanLat ** 2 * eta2);
  const ix = tanLat / (720 * rho * nu ** 5) * (61 + 90 * tanLat ** 2 + 45 * tanLat ** 4);
  const x = 1 / (cosLat * nu);
  const xi = 1 / (6 * cosLat * nu ** 3) * (nu / rho + 2 * tanLat ** 2);
  const xii = 1 / (120 * cosLat * nu ** 5) * (5 + 28 * tanLat ** 2 + 24 * tanLat ** 4);
  const xiia = 1 / (5040 * cosLat * nu ** 7) * (61 + 662 * tanLat ** 2 + 1320 * tanLat ** 4 + 720 * tanLat ** 6);
  return {
    lat: lat - vii * dE ** 2 + viii * dE ** 4 - ix * dE ** 6,
    lon: lon0 + x * dE - xi * dE ** 3 + xii * dE ** 5 - xiia * dE ** 7,
  };
}

function latLonToCartesian(latDeg, lonDeg, a, b) {
  const lat = degreesToRadians(latDeg);
  const lon = degreesToRadians(lonDeg);
  const e2 = 1 - (b * b) / (a * a);
  const nu = a / Math.sqrt(1 - e2 * Math.sin(lat) ** 2);
  return {
    x: nu * Math.cos(lat) * Math.cos(lon),
    y: nu * Math.cos(lat) * Math.sin(lon),
    z: (nu * (1 - e2)) * Math.sin(lat),
  };
}

function helmertTransformWgs84ToOsgb36(point) {
  const tx = -446.448;
  const ty = 125.157;
  const tz = -542.060;
  const scale = -20.4894e-6;
  const rx = secondsToRadians(-0.1502);
  const ry = secondsToRadians(-0.2470);
  const rz = secondsToRadians(-0.8421);
  return {
    x: tx + (1 + scale) * point.x - rz * point.y + ry * point.z,
    y: ty + rz * point.x + (1 + scale) * point.y - rx * point.z,
    z: tz - ry * point.x + rx * point.y + (1 + scale) * point.z,
  };
}

function helmertTransformOsgb36ToWgs84(point) {
  const tx = 446.448;
  const ty = -125.157;
  const tz = 542.060;
  const scale = 20.4894e-6;
  const rx = secondsToRadians(0.1502);
  const ry = secondsToRadians(0.2470);
  const rz = secondsToRadians(0.8421);
  return {
    x: tx + (1 + scale) * point.x - rz * point.y + ry * point.z,
    y: ty + rz * point.x + (1 + scale) * point.y - rx * point.z,
    z: tz - ry * point.x + rx * point.y + (1 + scale) * point.z,
  };
}

function cartesianToLatLon(x, y, z, a, b) {
  const e2 = 1 - (b * b) / (a * a);
  const p = Math.hypot(x, y);
  let lat = Math.atan2(z, p * (1 - e2));
  let previous;
  do {
    previous = lat;
    const nu = a / Math.sqrt(1 - e2 * Math.sin(lat) ** 2);
    lat = Math.atan2(z + e2 * nu * Math.sin(lat), p);
  } while (Math.abs(lat - previous) > 1e-12);
  return { lat, lon: Math.atan2(y, x) };
}

function osgb36LatLonToBng(lat, lon) {
  const a = 6377563.396;
  const b = 6356256.909;
  const f0 = 0.9996012717;
  const lat0 = degreesToRadians(49);
  const lon0 = degreesToRadians(-2);
  const n0 = -100000;
  const e0 = 400000;
  const e2 = 1 - (b * b) / (a * a);
  const n = (a - b) / (a + b);
  const sinLat = Math.sin(lat);
  const cosLat = Math.cos(lat);
  const tanLat = Math.tan(lat);
  const nu = a * f0 / Math.sqrt(1 - e2 * sinLat ** 2);
  const rho = a * f0 * (1 - e2) / ((1 - e2 * sinLat ** 2) ** 1.5);
  const eta2 = nu / rho - 1;
  const m = b * f0 * (
    (1 + n + 1.25 * n ** 2 + 1.25 * n ** 3) * (lat - lat0)
    - (3 * n + 3 * n ** 2 + 2.625 * n ** 3) * Math.sin(lat - lat0) * Math.cos(lat + lat0)
    + (1.875 * n ** 2 + 1.875 * n ** 3) * Math.sin(2 * (lat - lat0)) * Math.cos(2 * (lat + lat0))
    - (35 / 24) * n ** 3 * Math.sin(3 * (lat - lat0)) * Math.cos(3 * (lat + lat0))
  );
  const dLon = lon - lon0;
  const i = m + n0;
  const ii = nu / 2 * sinLat * cosLat;
  const iii = nu / 24 * sinLat * cosLat ** 3 * (5 - tanLat ** 2 + 9 * eta2);
  const iiia = nu / 720 * sinLat * cosLat ** 5 * (61 - 58 * tanLat ** 2 + tanLat ** 4);
  const iv = nu * cosLat;
  const v = nu / 6 * cosLat ** 3 * (nu / rho - tanLat ** 2);
  const vi = nu / 120 * cosLat ** 5 * (5 - 18 * tanLat ** 2 + tanLat ** 4 + 14 * eta2 - 58 * tanLat ** 2 * eta2);
  return {
    easting: e0 + iv * dLon + v * dLon ** 3 + vi * dLon ** 5,
    northing: i + ii * dLon ** 2 + iii * dLon ** 4 + iiia * dLon ** 6,
  };
}

function degreesToRadians(value) {
  return value * Math.PI / 180;
}

function radiansToDegrees(value) {
  return value * 180 / Math.PI;
}

function secondsToRadians(value) {
  return degreesToRadians(value / 3600);
}

function applyTransform() {
  const rect = elements.viewer.getBoundingClientRect();
  const scaledWidth = state.imageWidth * state.zoom;
  const scaledHeight = state.imageHeight * state.zoom;
  state.offsetX = clampAxisOffset(state.offsetX, rect.width, scaledWidth);
  state.offsetY = clampAxisOffset(state.offsetY, rect.height, scaledHeight);
  if (document.activeElement !== elements.zoomLabel) updateZoomInput();
  updateMeasurementOverlay();
  scheduleRender();
}

function scheduleRender() {
  if (state.renderRequest) return;
  state.renderRequest = requestAnimationFrame(() => {
    state.renderRequest = 0;
    renderViewport();
  });
}

function scheduleChunkRender() {
  if (state.renderRequest || state.chunkRenderRequest) return;
  state.chunkRenderRequest = window.setTimeout(() => {
    state.chunkRenderRequest = 0;
    scheduleRender();
  }, 16);
}

function renderViewport() {
  if (!state.manifest || !state.mapCanvas || !state.mapRenderer) return;
  try {
    const rect = elements.viewer.getBoundingClientRect();
    const dpr = Math.min(MAX_DEVICE_PIXEL_RATIO, window.devicePixelRatio || 1);
    const canvasWidth = Math.max(1, Math.floor(rect.width * dpr));
    const canvasHeight = Math.max(1, Math.floor(rect.height * dpr));
    if (state.mapCanvas.width !== canvasWidth || state.mapCanvas.height !== canvasHeight) {
      state.mapCanvas.width = canvasWidth;
      state.mapCanvas.height = canvasHeight;
      state.mapCanvas.style.width = `${rect.width}px`;
      state.mapCanvas.style.height = `${rect.height}px`;
    }

    prepareRendererFrame(rect, dpr);

    const crop = visibleImageCrop(rect);
    if (!crop) {
      state.activeLayerBitmapKeys = new Set();
      releaseUnusedLayerBitmaps(state.activeLayerBitmapKeys);
      return;
    }

    const activeBitmapKeys = new Set();
    const loadRequests = [];
    state.activeLayerBitmapKeys = activeBitmapKeys;
    for (const entry of state.layers.values()) {
      if (!entry.enabled) continue;
      if (entry.layer.kind === "weather-live") {
        drawLiveWeatherLayer(entry.layer, crop);
        continue;
      }
      const mip = chooseMip(entry.layer);
      const fallback = fallbackLayerRegion(entry.layer, crop, mip);
      if (fallback) {
        activeBitmapKeys.add(fallback.key);
        drawLayerBitmap(fallback, crop, dpr);
      }
      for (const region of layerDecodeRegions(crop, mip)) {
        const desiredKey = layerRegionCacheKey(entry.layer, mip, region);
        activeBitmapKeys.add(desiredKey);
        const decoded = state.layerBitmaps.get(desiredKey);
        if (decoded) {
          drawLayerBitmap(decoded, crop, dpr);
        } else {
          loadRequests.push({
            layer: entry.layer,
            mip,
            region,
            key: desiredKey,
            priority: layerLoadPriority(entry.layer, mip, region, crop),
          });
        }
      }
    }
    releaseUnusedLayerBitmaps(activeBitmapKeys);
    pruneStaleBitmapLoads();
    loadRequests.sort((a, b) => a.priority - b.priority);
    scheduleLayerLoadRequests(loadRequests);
  } catch (error) {
    if (state.mapRendererMode === "webgl") {
      fallbackToCanvasRenderer(error);
      return renderViewport();
    }
    throw error;
  }
}

function drawLiveWeatherLayer(layer, crop) {
  if (state.mapRendererMode !== "2d") return;
  const ctx = state.mapCtx;
  const live = state.liveWeather[layer.live_weather_metric];
  if (!ctx || !live?.canvas) return;
  const drawCrop = { left: crop.left, top: crop.top, right: crop.right, bottom: crop.bottom };
  const sx = drawCrop.left * live.canvas.width / state.imageWidth;
  const sy = drawCrop.top * live.canvas.height / state.imageHeight;
  const sw = (drawCrop.right - drawCrop.left) * live.canvas.width / state.imageWidth;
  const sh = (drawCrop.bottom - drawCrop.top) * live.canvas.height / state.imageHeight;
  const dx = state.offsetX + drawCrop.left * state.zoom;
  const dy = state.offsetY + drawCrop.top * state.zoom;
  const dw = (drawCrop.right - drawCrop.left) * state.zoom;
  const dh = (drawCrop.bottom - drawCrop.top) * state.zoom;
  ctx.imageSmoothingEnabled = true;
  ctx.imageSmoothingQuality = "high";
  ctx.drawImage(live.canvas, sx, sy, sw, sh, dx, dy, dw, dh);
}

function prepareRendererFrame(rect, dpr) {
  if (state.mapRendererMode === "webgl") {
    prepareWebGlFrame(rect, dpr);
    return;
  }
  prepareCanvasFrame(rect, dpr);
}

function prepareCanvasFrame(rect, dpr) {
  const ctx = state.mapCtx;
  if (!ctx) throw new Error("2D canvas context unavailable");
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  ctx.clearRect(0, 0, rect.width, rect.height);
  ctx.fillStyle = "#101820";
  ctx.fillRect(0, 0, rect.width, rect.height);
}

function prepareWebGlFrame(rect, dpr) {
  const renderer = state.mapRenderer;
  if (!renderer || renderer.mode !== "webgl") throw new Error("WebGL renderer unavailable");
  const gl = renderer.gl;
  gl.viewport(0, 0, state.mapCanvas.width, state.mapCanvas.height);
  gl.clearColor(16 / 255, 24 / 255, 32 / 255, 1);
  gl.clear(gl.COLOR_BUFFER_BIT);
  gl.useProgram(renderer.program);
  gl.bindBuffer(gl.ARRAY_BUFFER, renderer.buffer);
  gl.uniform2f(renderer.resolutionLocation, rect.width * dpr, rect.height * dpr);
}

function visibleImageCrop(rect) {
  const scaledWidth = state.imageWidth * state.zoom;
  const scaledHeight = state.imageHeight * state.zoom;
  const fitsWidth = scaledWidth <= rect.width + 0.5;
  const fitsHeight = scaledHeight <= rect.height + 0.5;
  const left = fitsWidth ? 0 : Math.max(0, -state.offsetX / state.zoom);
  const top = fitsHeight ? 0 : Math.max(0, -state.offsetY / state.zoom);
  const right = fitsWidth ? state.imageWidth : Math.min(state.imageWidth, (rect.width - state.offsetX) / state.zoom);
  const bottom = fitsHeight ? state.imageHeight : Math.min(state.imageHeight, (rect.height - state.offsetY) / state.zoom);
  if (right <= left || bottom <= top) return null;
  return { left, top, right, bottom };
}

function ensureLayerBitmapLoad(layer, mip, region, key, priority = 0) {
  if (state.layerBitmaps.has(key) || state.layerLoads.has(key)) return;
  const load = loadLayerBitmap(layer, mip, region, key, priority).finally(() => state.layerLoads.delete(key));
  state.layerLoads.set(key, load);
}

function scheduleLayerLoadRequests(requests) {
  for (const request of requests) state.pendingLayerLoadRequests.set(request.key, request);
  if (state.chunkLoadRequestTimer) window.clearTimeout(state.chunkLoadRequestTimer);
  state.chunkLoadRequestTimer = window.setTimeout(() => {
    state.chunkLoadRequestTimer = 0;
    flushLayerLoadRequests();
  }, CHUNK_LOAD_DEBOUNCE_MS);
}

function flushLayerLoadRequests() {
  const requests = Array.from(state.pendingLayerLoadRequests.values())
    .filter((request) => state.activeLayerBitmapKeys.has(request.key))
    .sort((a, b) => a.priority - b.priority);
  state.pendingLayerLoadRequests.clear();
  for (const request of requests) {
    ensureLayerBitmapLoad(request.layer, request.mip, request.region, request.key, request.priority);
  }
}

function enqueueBitmapLoad(task, key = null, priority = 0) {
  return new Promise((resolve, reject) => {
    state.bitmapLoadQueue.push({ task, key, priority, resolve, reject });
    state.bitmapLoadQueue.sort((a, b) => a.priority - b.priority);
    pumpBitmapLoadQueue();
  });
}

function pumpBitmapLoadQueue() {
  while (state.activeBitmapLoads < MAX_CONCURRENT_BITMAP_LOADS && state.bitmapLoadQueue.length) {
    const item = state.bitmapLoadQueue.shift();
    if (item.key && !state.activeLayerBitmapKeys.has(item.key)) {
      item.resolve(null);
      continue;
    }
    state.activeBitmapLoads += 1;
    item.task()
      .then(item.resolve, item.reject)
      .finally(() => {
        state.activeBitmapLoads -= 1;
        pumpBitmapLoadQueue();
      });
  }
}

function pruneStaleBitmapLoads() {
  const pending = [];
  for (const item of state.bitmapLoadQueue) {
    if (item.key && !state.activeLayerBitmapKeys.has(item.key)) {
      item.resolve(null);
    } else {
      pending.push(item);
    }
  }
  state.bitmapLoadQueue = pending;
  for (const key of state.pendingLayerLoadRequests.keys()) {
    if (!state.activeLayerBitmapKeys.has(key)) state.pendingLayerLoadRequests.delete(key);
  }
}

function releasePendingLayerRequests(layerName) {
  const layerPrefix = `${layerName}\n`;
  for (const key of Array.from(state.pendingLayerLoadRequests.keys())) {
    if (key.startsWith(layerPrefix)) state.pendingLayerLoadRequests.delete(key);
  }
  const pending = [];
  for (const item of state.bitmapLoadQueue) {
    if (item.key && item.key.startsWith(layerPrefix)) {
      item.resolve(null);
    } else {
      pending.push(item);
    }
  }
  state.bitmapLoadQueue = pending;
  for (const key of Array.from(state.activeLayerBitmapKeys)) {
    if (key.startsWith(layerPrefix)) state.activeLayerBitmapKeys.delete(key);
  }
}

function layerLoadPriority(layer, mip, region, crop) {
  const layerPriority = layer.kind === "base" ? 0 : layer.kind === "ore" ? 200000 : 100000;
  const factor = Number(mip.factor) || 1;
  const cropCenterX = (crop.left + crop.right) / (2 * factor);
  const cropCenterY = (crop.top + crop.bottom) / (2 * factor);
  const regionCenterX = (region.left + region.right) / 2;
  const regionCenterY = (region.top + region.bottom) / 2;
  return layerPriority + Math.hypot(regionCenterX - cropCenterX, regionCenterY - cropCenterY);
}

function fallbackLayerRegion(layer, crop, preferredMip) {
  const candidates = Array.from(state.layerBitmaps.values())
    .sort((a, b) => (Number(b.lastUsed) || 0) - (Number(a.lastUsed) || 0));
  for (const decoded of candidates) {
    if (!decoded.key.startsWith(`${layer.name}\n`)) continue;
    if (Number(decoded.mip.factor) === Number(preferredMip.factor)) continue;
    if (intersectImageCrop(crop, decoded)) return decoded;
  }
  return null;
}

function layerDecodeRegions(crop, mip) {
  const visible = mipVisibleRegion(crop, mip);
  const width = Number(mip.width) || Math.ceil(state.imageWidth / (Number(mip.factor) || 1));
  const height = Number(mip.height) || Math.ceil(state.imageHeight / (Number(mip.factor) || 1));
  const chunk = Number(mip.tiles?.size) || DECODE_CHUNK_PIXELS;
  const leftChunk = Math.max(0, Math.floor(visible.left / chunk) * chunk);
  const topChunk = Math.max(0, Math.floor(visible.top / chunk) * chunk);
  const rightChunk = Math.min(width, Math.ceil(visible.right / chunk) * chunk);
  const bottomChunk = Math.min(height, Math.ceil(visible.bottom / chunk) * chunk);
  const regions = [];
  for (let top = topChunk; top < bottomChunk; top += chunk) {
    for (let left = leftChunk; left < rightChunk; left += chunk) {
      if (mip.tiles) {
        regions.push({
          left,
          top,
          right: Math.min(width, left + chunk),
          bottom: Math.min(height, top + chunk),
          tileX: left / chunk,
          tileY: top / chunk,
        });
      } else {
        regions.push({
          left: Math.max(visible.left, left),
          top: Math.max(visible.top, top),
          right: Math.min(width, visible.right, left + chunk),
          bottom: Math.min(height, visible.bottom, top + chunk),
        });
      }
    }
  }
  return regions;
}

function mipVisibleRegion(crop, mip) {
  const factor = Number(mip.factor) || 1;
  const width = Number(mip.width) || Math.ceil(state.imageWidth / factor);
  const height = Number(mip.height) || Math.ceil(state.imageHeight / factor);
  return {
    left: Math.max(0, Math.floor(crop.left / factor)),
    top: Math.max(0, Math.floor(crop.top / factor)),
    right: Math.min(width, Math.ceil(crop.right / factor)),
    bottom: Math.min(height, Math.ceil(crop.bottom / factor)),
  };
}

function intersectImageCrop(crop, decoded) {
  const factor = Number(decoded.mip.factor) || 1;
  const decodedCrop = {
    left: decoded.region.left * factor,
    top: decoded.region.top * factor,
    right: decoded.region.right * factor,
    bottom: decoded.region.bottom * factor,
  };
  const left = Math.max(crop.left, decodedCrop.left);
  const top = Math.max(crop.top, decodedCrop.top);
  const right = Math.min(crop.right, decodedCrop.right);
  const bottom = Math.min(crop.bottom, decodedCrop.bottom);
  if (right <= left || bottom <= top) return null;
  return { left, top, right, bottom };
}

async function loadLayerBitmap(layer, mip, region, key, priority) {
  const bitmap = await enqueueBitmapLoad(async () => {
    if (!state.layers.get(layer.name)?.enabled) return null;
    if (!state.activeLayerBitmapKeys.has(key)) return null;
    const url = layerRegionUrl(layer, mip, region);
    const blob = mip.tiles ? await fetchBlob(url) : await loadSourceBlob(url);
    if (!state.layers.get(layer.name)?.enabled) return null;
    if (!state.activeLayerBitmapKeys.has(key)) return null;
    if (mip.tiles) return createLayerImageBitmap(blob);
    return createLayerImageBitmap(blob, region.left, region.top, region.right - region.left, region.bottom - region.top);
  }, key, priority);
  if (!bitmap) return;
  const entry = state.layers.get(layer.name);
  if (!entry?.enabled || !state.activeLayerBitmapKeys.has(key) || !key.startsWith(`${layerCacheKey(layer, chooseMip(layer))}\n`)) {
    if (typeof bitmap.close === "function") bitmap.close();
    return;
  }
  state.layerBitmaps.set(key, { key, bitmap, mip, region, lastUsed: performance.now() });
  pruneLayerBitmapCache(state.activeLayerBitmapKeys);
  scheduleChunkRender();
}

function createLayerImageBitmap(source, ...args) {
  const options = state.mapRendererMode === "webgl"
    ? { colorSpaceConversion: "none", premultiplyAlpha: "none" }
    : null;
  if (!options) return createImageBitmap(source, ...args);
  try {
    return createImageBitmap(source, ...args, options);
  } catch (_error) {
    return createImageBitmap(source, ...args);
  }
}

async function loadSourceBlob(url) {
  if (state.sourceBlobs.has(url)) return state.sourceBlobs.get(url);
  const load = fetchBlob(url);
  state.sourceBlobs.set(url, load);
  try {
    return await load;
  } catch (error) {
    state.sourceBlobs.delete(url);
    throw error;
  }
}

async function fetchBlob(url) {
  const response = await fetch(url, { cache: "force-cache" });
  if (!response.ok) throw new Error(`${response.status} ${response.statusText}`);
  return response.blob();
}

function drawLayerBitmap(decoded, crop, dpr) {
  if (state.mapRendererMode === "webgl") {
    drawLayerBitmapWebGl(decoded, crop, dpr);
    return;
  }
  drawLayerBitmap2d(decoded, crop);
}

function drawLayerBitmap2d(decoded, crop) {
  const ctx = state.mapCtx;
  if (!ctx) return;
  const drawCrop = intersectImageCrop(crop, decoded);
  if (!drawCrop) return;
  decoded.lastUsed = performance.now();
  const factor = Number(decoded.mip.factor) || 1;
  const sx = drawCrop.left / factor - decoded.region.left;
  const sy = drawCrop.top / factor - decoded.region.top;
  const sw = (drawCrop.right - drawCrop.left) / factor;
  const sh = (drawCrop.bottom - drawCrop.top) / factor;
  const dx = state.offsetX + drawCrop.left * state.zoom;
  const dy = state.offsetY + drawCrop.top * state.zoom;
  const dw = (drawCrop.right - drawCrop.left) * state.zoom;
  const dh = (drawCrop.bottom - drawCrop.top) * state.zoom;
  ctx.imageSmoothingEnabled = !(Number(decoded.mip.factor) === 1 && state.zoom >= 1);
  ctx.drawImage(decoded.bitmap, sx, sy, sw, sh, dx, dy, dw, dh);
}

function drawLayerBitmapWebGl(decoded, crop, dpr) {
  const renderer = state.mapRenderer;
  if (!renderer || renderer.mode !== "webgl") return;
  const drawCrop = intersectImageCrop(crop, decoded);
  if (!drawCrop) return;
  decoded.lastUsed = performance.now();
  const factor = Number(decoded.mip.factor) || 1;
  const sx = drawCrop.left / factor - decoded.region.left;
  const sy = drawCrop.top / factor - decoded.region.top;
  const sw = (drawCrop.right - drawCrop.left) / factor;
  const sh = (drawCrop.bottom - drawCrop.top) / factor;
  const dx = (state.offsetX + drawCrop.left * state.zoom) * dpr;
  const dy = (state.offsetY + drawCrop.top * state.zoom) * dpr;
  const dw = (drawCrop.right - drawCrop.left) * state.zoom * dpr;
  const dh = (drawCrop.bottom - drawCrop.top) * state.zoom * dpr;
  const textureInfo = ensureWebGlTexture(decoded);
  const gl = renderer.gl;
  const smoothing = !(Number(decoded.mip.factor) === 1 && state.zoom >= 1);
  configureTextureFiltering(gl, textureInfo, smoothing);

  const u1 = sx / decoded.bitmap.width;
  const v1 = sy / decoded.bitmap.height;
  const u2 = (sx + sw) / decoded.bitmap.width;
  const v2 = (sy + sh) / decoded.bitmap.height;
  const x1 = dx;
  const y1 = dy;
  const x2 = dx + dw;
  const y2 = dy + dh;
  const vertices = new Float32Array([
    x1, y1, u1, v1,
    x2, y1, u2, v1,
    x1, y2, u1, v2,
    x1, y2, u1, v2,
    x2, y1, u2, v1,
    x2, y2, u2, v2,
  ]);

  gl.bindTexture(gl.TEXTURE_2D, textureInfo.texture);
  gl.bindBuffer(gl.ARRAY_BUFFER, renderer.buffer);
  gl.bufferData(gl.ARRAY_BUFFER, vertices, gl.STREAM_DRAW);
  gl.enableVertexAttribArray(renderer.positionLocation);
  gl.vertexAttribPointer(renderer.positionLocation, 2, gl.FLOAT, false, 16, 0);
  gl.enableVertexAttribArray(renderer.texCoordLocation);
  gl.vertexAttribPointer(renderer.texCoordLocation, 2, gl.FLOAT, false, 16, 8);
  gl.uniform1i(renderer.textureLocation, 0);
  gl.drawArrays(gl.TRIANGLES, 0, 6);
}

function ensureWebGlTexture(decoded) {
  const renderer = state.mapRenderer;
  if (!renderer || renderer.mode !== "webgl") throw new Error("WebGL renderer unavailable");
  const existing = state.layerTextures.get(decoded.key);
  if (existing) {
    existing.lastUsed = performance.now();
    return existing;
  }
  const gl = renderer.gl;
  const texture = gl.createTexture();
  if (!texture) throw new Error("Failed to create WebGL texture");
  gl.activeTexture(gl.TEXTURE0);
  gl.bindTexture(gl.TEXTURE_2D, texture);
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
  gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, decoded.bitmap);
  const textureInfo = { key: decoded.key, gl, texture, smoothing: true, lastUsed: performance.now() };
  state.layerTextures.set(decoded.key, textureInfo);
  return textureInfo;
}

function configureTextureFiltering(gl, textureInfo, smoothing) {
  if (textureInfo.smoothing === smoothing) return;
  gl.bindTexture(gl.TEXTURE_2D, textureInfo.texture);
  const filter = smoothing ? gl.LINEAR : gl.NEAREST;
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, filter);
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, filter);
  textureInfo.smoothing = smoothing;
}

function deleteLayerTexture(key) {
  const textureInfo = state.layerTextures.get(key);
  if (!textureInfo) return;
  textureInfo.gl.deleteTexture(textureInfo.texture);
  state.layerTextures.delete(key);
}

function releaseAllLayerTextures() {
  for (const textureInfo of state.layerTextures.values()) {
    textureInfo.gl.deleteTexture(textureInfo.texture);
  }
  state.layerTextures.clear();
}

function releaseLayerBitmaps(layerName) {
  for (const [key, decoded] of state.layerBitmaps) {
    if (!key.startsWith(`${layerName}\n`)) continue;
    deleteLayerTexture(key);
    if (typeof decoded.bitmap.close === "function") decoded.bitmap.close();
    state.layerBitmaps.delete(key);
  }
}

function releaseUnusedLayerBitmaps(activeKeys) {
  pruneLayerBitmapCache(activeKeys);
}

function pruneLayerBitmapCache(activeKeys = new Set()) {
  if (state.layerBitmaps.size <= MAX_TILE_BITMAPS) return;

  const candidates = Array.from(state.layerBitmaps.entries())
    .filter(([key]) => !activeKeys.has(key))
    .sort((a, b) => (Number(a[1].lastUsed) || 0) - (Number(b[1].lastUsed) || 0));

  for (const [key, decoded] of candidates) {
    if (state.layerBitmaps.size <= MAX_TILE_BITMAPS) break;
    deleteLayerTexture(key);
    if (typeof decoded.bitmap.close === "function") decoded.bitmap.close();
    state.layerBitmaps.delete(key);
  }
}

function clearBitmapCaches() {
  releaseAllLayerTextures();
  for (const decoded of state.layerBitmaps.values()) {
    if (typeof decoded.bitmap.close === "function") decoded.bitmap.close();
  }
  state.layerBitmaps.clear();
  state.layerLoads.clear();
  state.sourceBlobs.clear();
  for (const item of state.bitmapLoadQueue) item.resolve(null);
  state.bitmapLoadQueue = [];
  state.pendingLayerLoadRequests.clear();
  state.activeLayerBitmapKeys = new Set();
  if (state.chunkLoadRequestTimer) {
    window.clearTimeout(state.chunkLoadRequestTimer);
    state.chunkLoadRequestTimer = 0;
  }
  if (state.chunkRenderRequest) {
    window.clearTimeout(state.chunkRenderRequest);
    state.chunkRenderRequest = 0;
  }
  for (const sample of state.samples.values()) {
    sample.canvas.width = 0;
    sample.canvas.height = 0;
  }
  state.samples.clear();
  state.sampleLoads.clear();
  for (const tile of state.sampleTiles.values()) {
    tile.canvas.width = 0;
    tile.canvas.height = 0;
  }
  state.sampleTiles.clear();
  state.sampleTileLoads.clear();
  state.sampleGeneration += 1;
}

function screenToImage(clientX, clientY) {
  const rect = elements.viewer.getBoundingClientRect();
  return {
    x: (clientX - rect.left - state.offsetX) / state.zoom,
    y: (clientY - rect.top - state.offsetY) / state.zoom,
  };
}

function sampleFromEvent(event) {
  const image = screenToImage(event.clientX, event.clientY);
  const point = statusPointFromImage(image.x, image.y);
  const samplePoint = {
    ...point,
    clientX: event.clientX,
    clientY: event.clientY,
  };
  if (image.x < 0 || image.y < 0 || image.x >= state.imageWidth || image.y >= state.imageHeight) {
    return samplePoint;
  }
  if (!isInsideHeightDataBounds(image.x, image.y)) {
    return {
      ...samplePoint,
      height: null,
      minecraftHeight: 62,
    };
  }
  const scale = Number(state.manifest.scale || 1);
  const height = samplePixel("height", image.x, image.y);
  const minecraftHeight = minecraftHeightFromRawHeight(height);
  return {
    ...samplePoint,
    height,
    minecraftHeight,
  };
}

function statusPointFromImage(imageX, imageY) {
  const scale = Number(state.manifest?.scale || 1);
  const world = state.manifest?.world || {};
  const tileSize = Number(state.manifest?.tile_size || 512);
  const dataX = Math.floor(imageX * scale);
  const dataZ = Math.floor(imageY * scale);
  return {
    imageX,
    imageY,
    dataX,
    dataZ,
    minecraftX: Number(world.minecraft_min_x || 0) + dataX,
    minecraftZ: Number(world.minecraft_min_z || 0) + dataZ,
    tileX: Math.floor(dataX / tileSize),
    tileZ: Math.floor(dataZ / tileSize),
    localX: ((dataX % tileSize) + tileSize) % tileSize,
    localZ: ((dataZ % tileSize) + tileSize) % tileSize,
    insideWorld: imageX >= 0 && imageY >= 0 && imageX < state.imageWidth && imageY < state.imageHeight,
  };
}

function updateStatus(event) {
  if (!event || !Number.isFinite(event.clientX) || !Number.isFinite(event.clientY)) {
    if (state.lastStatusPoint
      && Number.isFinite(state.lastStatusPoint.clientX)
      && Number.isFinite(state.lastStatusPoint.clientY)) {
      event = {
        clientX: state.lastStatusPoint.clientX,
        clientY: state.lastStatusPoint.clientY,
      };
    } else {
      return;
    }
  }
  state.lastStatusPoint = { clientX: event.clientX, clientY: event.clientY };
  const sample = sampleFromEvent(event);
  const heightText = minecraftHeightText(sample);
  const bng = bngText(sample.dataX, sample.dataZ);
  const details = statusDetails(sample);
  setStatus(`Minecraft x ${sample.minecraftX}, y ${heightText}, z ${sample.minecraftZ} | data ${sample.dataX},${sample.dataZ} | tile ${String(sample.tileX).padStart(3, "0")}_${String(sample.tileZ).padStart(3, "0")} cell ${sample.localX},${sample.localZ}${bng}${details}`);
}

function bngText(dataX, dataZ) {
  const geo = state.manifest.georeferencing || {};
  const world = state.manifest.world || {};
  if ([geo.bng_min_easting, geo.bng_max_easting, geo.bng_min_northing, geo.bng_max_northing].some((value) => value === undefined)) return "";
  const easting = Number(geo.bng_min_easting) + (dataX + 0.5) * (Number(geo.bng_max_easting) - Number(geo.bng_min_easting)) / Number(world.width);
  const northing = Number(geo.bng_max_northing) - (dataZ + 0.5) * (Number(geo.bng_max_northing) - Number(geo.bng_min_northing)) / Number(world.depth);
  return ` | BNG E ${easting.toFixed(0)}, N ${northing.toFixed(0)}`;
}

function minecraftHeightText(sample) {
  if (!isLayerEnabled("height")) return "—";
  if (sample.height === undefined) return "loading…";
  if (sample.height === null || sample.minecraftHeight === null || sample.minecraftHeight === undefined) return "62";
  return `${sample.minecraftHeight}`;
}

function minecraftHeightFromRawHeight(rawHeightDecimetres) {
  if (rawHeightDecimetres === undefined) return undefined;
  if (rawHeightDecimetres === null) return null;

  const metres = rawHeightDecimetres * 0.1;
  const model = minecraftHeightModel();
  const highlandDenominator = model.highlandFullMetres - model.highlandStartMetres;
  const highlandWeight = smoothstepNumber(
    highlandDenominator === 0
      ? (metres >= model.highlandStartMetres ? 1 : 0)
      : (metres - model.highlandStartMetres) / highlandDenominator
  );
  const lowlandWeight = metres <= 0
    ? 1
    : 1 - clampNumber(metres / model.lowlandCeilingMetres, 0, 1);
  const lowlandScale = model.heightScale + model.lowlandExtraScale * lowlandWeight;
  const finalScale = lerpNumber(lowlandScale, model.highlandScale, highlandWeight);

  return model.seaLevelY + Math.round(metres * finalScale);
}

function minecraftHeightModel() {
  const manifest = state.manifest || {};
  const world = manifest.world || {};
  const height = manifest.height || {};
  const generator = manifest.generator || manifest.worldgen || manifest.ukgeo_generator || {};
  const model = manifest.minecraft_height || manifest.height_model || world.height_model || height.minecraft || generator.height || {};

  return {
    seaLevelY: numberFromModel(model, world, height, generator, "sea_level_y", "seaLevelY", 64),
    heightScale: numberFromModel(model, world, height, generator, "height_scale", "heightScale", 0.18),
    lowlandExtraScale: numberFromModel(model, world, height, generator, "lowland_extra_scale", "lowlandExtraScale", 0.03),
    lowlandCeilingMetres: numberFromModel(model, world, height, generator, "lowland_ceiling_metres", "lowlandCeilingMetres", 120.0),
    highlandScale: numberFromModel(model, world, height, generator, "highland_scale", "highlandScale", 0.2),
    highlandStartMetres: numberFromModel(model, world, height, generator, "highland_start_metres", "highlandStartMetres", 120.0),
    highlandFullMetres: numberFromModel(model, world, height, generator, "highland_full_metres", "highlandFullMetres", 750.0),
  };
}

function numberFromModel(model, world, height, generator, snakeKey, camelKey, fallback) {
  const candidates = [
    model?.[snakeKey], model?.[camelKey],
    generator?.[snakeKey], generator?.[camelKey],
    height?.[snakeKey], height?.[camelKey],
    world?.[snakeKey], world?.[camelKey],
    state.manifest?.[snakeKey], state.manifest?.[camelKey],
  ];

  for (const value of candidates) {
    const number = Number(value);
    if (Number.isFinite(number)) return number;
  }
  return fallback;
}

function clampNumber(value, min, max) {
  return Math.max(min, Math.min(max, value));
}

function smoothstepNumber(value) {
  const t = clampNumber(value, 0, 1);
  return t * t * (3 - 2 * t);
}

function lerpNumber(start, end, amount) {
  return start + (end - start) * amount;
}

function statusDetails(sample) {
  const overlays = [];
  const ores = [];
  const animalCandidates = [];
  const animalFeaturesEnabled = hasEnabledAnimalLayer();

  for (const entry of state.layers.values()) {
    if (entry.layer.kind === "base") continue;

    const isAnimalLayer = isAnimalSourceLayer(entry.layer);
    if (!entry.enabled && (!isAnimalLayer || !animalFeaturesEnabled)) continue;

    const value = samplePixel(
        entry.layer.name,
        sample.imageX,
        sample.imageY
    );

    if (value === null || value === undefined || value === 0) continue;

    if (entry.layer.kind === "ore") {
      if (!entry.enabled) continue;
      const oreText = oreAmountText(entry.layer.ore, value);
      if (oreText) ores.push(`${entry.layer.ore}: ${oreText}`);
    } else if (entry.layer.kind === "animal") {
      continue;
    } else {
      const label = overlayValueLabel(entry.layer, value);
      if (entry.enabled) overlays.push(`${labelFor(entry.layer.name)}: ${label}`);

      // Animal lookup must not depend on the overlay being visible. Use the
      // same sampled class plus aliases from the manifest class table.
      if (animalFeaturesEnabled && isAnimalLayer) {
        animalCandidates.push(...classCandidateValues(entry.layer.name, value));
      }
    }
  }

  const riverExtras = riverOrderHalfWidthExtras(sample);
  if (riverExtras.length) overlays.push(...riverExtras);

  const parts = [];
  if (overlays.length) parts.push(overlays.join(" | "));
  if (ores.length) parts.push(`Ores ${ores.join(", ")}`);
  if (animalFeaturesEnabled) {
    const animalText = animalsForSample(sample, animalCandidates);
    if (animalText && animalText !== "—") parts.push(`Animals: ${animalText}`);
  }

  return parts.length ? ` | ${parts.join(" | ")}` : "";
}

/** When river_order / river_half_width sample layers exist in the hover manifest, show them on river cells. */
function riverOrderHalfWidthExtras(sample) {
  const extras = [];
  const riversEntry = state.layers.get("rivers") || state.layers.get("river");
  if (!riversEntry) return extras;
  const riverValue = samplePixel("rivers", sample.imageX, sample.imageY);
  const riverAlt = riverValue == null ? samplePixel("river", sample.imageX, sample.imageY) : riverValue;
  if (riverAlt === null || riverAlt === undefined || riverAlt === 0) return extras;

  const orderNames = ["river_order", "order"];
  const widthNames = ["river_half_width", "half_width"];
  for (const name of orderNames) {
    if (!state.layers.has(name)) continue;
    const value = samplePixel(name, sample.imageX, sample.imageY);
    if (value === null || value === undefined || value === 0) continue;
    extras.push(`Strahler ${value}`);
    break;
  }
  for (const name of widthNames) {
    if (!state.layers.has(name)) continue;
    const value = samplePixel(name, sample.imageX, sample.imageY);
    if (value === null || value === undefined || value === 0) continue;
    extras.push(`half_width ${value}`);
    break;
  }
  return extras;
}

function hasEnabledAnimalLayer() {
  for (const entry of state.layers.values()) {
    if (entry?.layer?.kind === "animal" && entry.enabled) return true;
  }
  return false;
}

function isLayerEnabled(layerName) {
  return Boolean(state.layers.get(layerName)?.enabled);
}

function isAnimalSourceLayer(layer) {
  const name = normaliseAnimalKey(layer?.name || "");
  const kind = normaliseAnimalKey(layer?.kind || "");
  const label = normaliseAnimalKey(layer?.label || layer?.title || "");
  return (
    name === "vegetation" ||
    name === "biome" ||
    name === "biomes" ||
    name === "landcover" ||
    name === "land_cover" ||
    name.includes("vegetation") ||
    name.includes("biome") ||
    name.includes("landcover") ||
    name.includes("land_cover") ||
    kind === "vegetation" ||
    kind === "biome" ||
    kind === "landcover" ||
    kind === "land_cover" ||
    label.includes("vegetation") ||
    label.includes("biome") ||
    label.includes("landcover") ||
    label.includes("land_cover")
  );
}

function classCandidateValues(layerName, value) {
  const values = [];
  const add = (candidate) => {
    if (candidate === undefined || candidate === null || candidate === "") return;
    values.push(candidate);
  };

  add(value);
  add(String(value));
  add(classLabel(layerName, value));

  const classInfo = classInfoFor(layerName, value);
  if (classInfo && typeof classInfo === "object") {
    add(classInfo.name);
    add(classInfo.label);
    add(classInfo.id);
    add(classInfo.key);
    add(classInfo.biome);
    add(classInfo.biome_id);
    add(classInfo.biomeId);
    add(classInfo.landcover);
    add(classInfo.landcover_class);
    add(classInfo.landcoverClass);
  }

  return values;
}

function classInfoFor(layerName, value) {
  const keys = classManifestKeys(layerName);
  for (const key of keys) {
    const classes = state.manifest?.[key]?.classes;
    const info = classes?.[String(value)];
    if (info) return info;
  }
  return null;
}

function classManifestKeys(layerName) {
  const keys = [];
  const add = (key) => {
    if (key && !keys.includes(key)) keys.push(key);
  };

  const normalised = normaliseAnimalKey(layerName);
  add(layerName);
  add(normalised);
  if (layerName === "surface" || normalised === "surface") add("surface_geology");
  if (isAnimalSourceLayer({ name: layerName })) {
    add("biome_regions");
    add("biome_region");
    add("vegetation");
    add("biome");
    add("biomes");
    add("landcover");
    add("land_cover");
  }

  return keys;
}

function oreAmountText(oreName, score) {
  const settings = ORE_ATTEMPT_SETTINGS[oreName];
  if (!settings || score <= 0) return null;

  const normalAttempts = settings.base + Math.round(settings.maxBonus * (score / 255));
  const backgroundAttempts = (settings.base + settings.maxBonus) * BACKGROUND_ORE_ATTEMPT_MULTIPLIER;

  if (backgroundAttempts <= 0) return null;

  const oreAreaAttempts = normalAttempts * ORE_AREA_ATTEMPT_MULTIPLIER;
  const rawMultiplier = oreAreaAttempts / backgroundAttempts;
  const displayMultiplier = rawMultiplier / ORE_DISPLAY_MULTIPLIER_DIVISOR;
  return `${formatMultiplier(displayMultiplier)}x`;
}

function formatMultiplier(multiplier) {
  if (!Number.isFinite(multiplier)) return "0";

  const decimals = multiplier >= 10 || Number.isInteger(multiplier) ? 0 : 1;
  return multiplier.toFixed(decimals);
}

function classLabel(layerName, value) {
  const info = classInfoFor(layerName, value);
  return info?.name || info?.label || info?.id || info?.key || String(value);
}

// Trees layer cell value: type << 6 | density (0..63), see ukgeo-tools make-tree-tiles.
const TREE_TYPE_NAMES = ["broadleaf", "conifer", "mixed", "parkland / hedgerow"];

function treesValueLabel(value) {
  const raw = Number(value) || 0;
  const density = raw & 63;
  if (density === 0) return "none";
  return `${TREE_TYPE_NAMES[raw >> 6]}, ${Math.round((density / 63) * 100)}% cover`;
}

function overlayValueLabel(layer, value) {
  if (layer?.value_format === "percent") {
    return `${Math.round(Number(value) || 0)}%`;
  }
  if (layer?.value_format === "precipitation_mm") {
    const number = Number(value) || 0;
    if (number < 0.05) return "trace";
    return `${number.toFixed(number < 1 ? 1 : 0)} mm/h`;
  }
  const name = String(layer?.name || "");
  if (name === "trees") return treesValueLabel(value);
  if (name === "rivers" || name === "river") {
    const score = Number(value) || 0;
    if (score <= 0) return "—";
    return `present (${score})`;
  }
  if (name === "river_order" || name === "order") {
    return `Strahler ${Number(value) || 0}`;
  }
  if (name === "river_half_width" || name === "half_width") {
    return `half_width ${Number(value) || 0}`;
  }
  return classLabel(layer?.name || "", value);
}

function resetLiveWeatherState() {
  if (state.liveWeather.timer) {
    window.clearTimeout(state.liveWeather.timer);
  }
  state.liveWeather = {
    timer: 0,
    loading: false,
    downfall_coverage: null,
    snowfall: null,
  };
}

function hasEnabledLiveWeatherLayer() {
  for (const entry of state.layers.values()) {
    if (entry?.layer?.kind === "weather-live" && entry.enabled) return true;
  }
  return false;
}

function stopLiveWeatherRefreshIfUnused() {
  if (hasEnabledLiveWeatherLayer()) return;
  if (state.liveWeather.timer) {
    window.clearTimeout(state.liveWeather.timer);
    state.liveWeather.timer = 0;
  }
}

async function fetchLiveWeather(manifest, { prefetch = false } = {}) {
  const config = manifest?.live_weather;
  const grid = config?.grid;
  if (!config || !grid?.latitudes?.length || !grid?.longitudes?.length) return;
  if (!prefetch && !hasEnabledLiveWeatherLayer()) return;
  if (state.liveWeather.loading) return;
  state.liveWeather.loading = true;
  try {
    const metricGrid = config.grid || grid;
    if (config.prefer_forecast_api) {
      const payloads = await fetchOpenMeteoWeather(config);
      const metrics = decodeLiveWeatherMetrics(config, payloads);
      state.liveWeather.downfall_coverage = await createLiveWeatherMetric(
        "downfall_coverage",
        metrics.downfall_coverage,
        metricGrid.columns,
        metricGrid.rows
      );
      state.liveWeather.snowfall = await createLiveWeatherMetric(
        "snowfall",
        metrics.snowfall,
        metricGrid.columns,
        metricGrid.rows
      );
    } else {
      try {
        const radar = await fetchRainViewerRadar(config);
        state.liveWeather.downfall_coverage = radar.downfall_coverage;
        state.liveWeather.snowfall = radar.snowfall;
      } catch (error) {
        if (!config.forecast_api_fallback) throw error;
        console.warn("[hoverpreview] RainViewer radar failed; using Open-Meteo forecast fallback", error);
        const payloads = await fetchOpenMeteoWeather(config);
        const metrics = decodeLiveWeatherMetrics(config, payloads);
        state.liveWeather.downfall_coverage = await createLiveWeatherMetric(
          "downfall_coverage",
          metrics.downfall_coverage,
          metricGrid.columns,
          metricGrid.rows
        );
        state.liveWeather.snowfall = await createLiveWeatherMetric(
          "snowfall",
          metrics.snowfall,
          metricGrid.columns,
          metricGrid.rows
        );
      }
    }
    scheduleRender();
    refreshStatus();
  } finally {
    state.liveWeather.loading = false;
    if (state.liveWeather.timer) window.clearTimeout(state.liveWeather.timer);
    state.liveWeather.timer = 0;
    if (hasEnabledLiveWeatherLayer()) {
      state.liveWeather.timer = window.setTimeout(() => {
        fetchLiveWeather(manifest).catch((error) => console.warn("[hoverpreview] Live weather refresh failed", error));
      }, LIVE_WEATHER_REFRESH_MS);
    }
  }
}

async function fetchRainViewerRadar(config) {
  const provider = config?.tile_provider || {};
  const metaUrl = String(provider.meta_url || LIVE_WEATHER_RAINVIEWER_META_URL);
  const response = await fetch(metaUrl, { cache: "no-store" });
  if (!response.ok) throw new Error(`RainViewer meta ${response.status}`);
  const meta = await response.json();
  const host = String(meta?.host || "").replace(/\/+$/, "");
  const past = Array.isArray(meta?.radar?.past) ? meta.radar.past : [];
  const frame = past.length ? past[past.length - 1] : null;
  if (!host || !frame?.path) throw new Error("RainViewer weather-maps.json missing host/path");

  const grid = config.grid;
  const latitudes = Array.from(grid.latitudes || [], (value) => Number(value));
  const longitudes = Array.from(grid.longitudes || [], (value) => Number(value));
  const columns = Math.max(1, Number(grid.columns) || 1);
  const rows = Math.max(1, Number(grid.rows) || Math.floor(latitudes.length / columns) || 1);
  const bbox = rainViewerGridBBox(latitudes, longitudes);
  // max_tiles is per snow-mode path; dual-fetch (snow=0 + snow=1) doubles HTTP.
  const maxTiles = Math.max(1, Number(provider.max_tiles) || LIVE_WEATHER_RAINVIEWER_MAX_TILES);
  const zoom = chooseRainViewerZoom(bbox, maxTiles);
  const range = rainViewerTileRange(bbox, zoom);
  const tileCount = (range.maxX - range.minX + 1) * (range.maxY - range.minY + 1);
  if (tileCount > maxTiles) {
    throw new Error(`RainViewer tile count ${tileCount} exceeds cap ${maxTiles} at z=${zoom}`);
  }

  const size = Number(provider.size) || LIVE_WEATHER_RAINVIEWER_TILE_SIZE;
  const color = Number.isFinite(Number(provider.color)) ? Number(provider.color) : LIVE_WEATHER_RAINVIEWER_COLOR;
  const smooth = Number.isFinite(Number(provider.smooth)) ? Number(provider.smooth) : LIVE_WEATHER_RAINVIEWER_SMOOTH;
  const path = String(frame.path);
  const [intensityData, maskData] = await Promise.all([
    stitchRainViewerTiles(host, path, size, zoom, range, color, smooth, 0),
    stitchRainViewerTiles(host, path, size, zoom, range, color, smooth, 1),
  ]);

  const total = columns * rows;
  const rainValues = new Float32Array(total);
  const snowValues = new Float32Array(total);
  const n = 2 ** zoom;
  for (let start = 0; start < total; start += LIVE_WEATHER_SAMPLE_BATCH_POINTS) {
    const end = Math.min(total, start + LIVE_WEATHER_SAMPLE_BATCH_POINTS);
    for (let index = start; index < end; index += 1) {
      const lat = latitudes[index];
      const lon = longitudes[index];
      if (!Number.isFinite(lat) || !Number.isFinite(lon)) continue;
      const merc = wgs84ToWebMercatorPixel(lon, lat, n, size);
      const px = Math.round(merc.x - range.minX * size);
      const py = Math.round(merc.y - range.minY * size);
      if (px < 0 || py < 0 || px >= intensityData.width || py >= intensityData.height) continue;
      const src = (py * intensityData.width + px) * 4;
      const mr = maskData.data[src];
      const mg = maskData.data[src + 1];
      const mb = maskData.data[src + 2];
      const ma = maskData.data[src + 3];
      const ir = intensityData.data[src];
      const ig = intensityData.data[src + 1];
      const ib = intensityData.data[src + 2];
      const ia = intensityData.data[src + 3];
      const mm = rainViewerIntensityToMm(ir, ig, ib, ia);
      if (isRainViewerSnowTint(mr, mg, mb, ma)) {
        snowValues[index] = mm;
      } else {
        rainValues[index] = mm;
      }
    }
    if (end < total) await yieldToBrowser();
  }
  return {
    downfall_coverage: await createLiveWeatherMetric("downfall_coverage", rainValues, columns, rows),
    snowfall: await createLiveWeatherMetric("snowfall", snowValues, columns, rows),
  };
}

async function stitchRainViewerTiles(host, path, size, zoom, range, color, smooth, snow) {
  const tiles = [];
  const fetches = [];
  for (let ty = range.minY; ty <= range.maxY; ty += 1) {
    for (let tx = range.minX; tx <= range.maxX; tx += 1) {
      const url = `${host}${path}/${size}/${zoom}/${tx}/${ty}/${color}/${smooth}_${snow}.png`;
      fetches.push(
        loadRainViewerTile(url).then((bitmap) => {
          tiles.push({ x: tx, y: ty, bitmap });
        })
      );
    }
  }
  await Promise.all(fetches);
  const stitch = document.createElement("canvas");
  stitch.width = (range.maxX - range.minX + 1) * size;
  stitch.height = (range.maxY - range.minY + 1) * size;
  const stitchCtx = stitch.getContext("2d", { willReadFrequently: true });
  stitchCtx.clearRect(0, 0, stitch.width, stitch.height);
  for (const tile of tiles) {
    stitchCtx.drawImage(tile.bitmap, (tile.x - range.minX) * size, (tile.y - range.minY) * size);
    if (typeof tile.bitmap.close === "function") tile.bitmap.close();
  }
  return stitchCtx.getImageData(0, 0, stitch.width, stitch.height);
}

/** RainViewer snow=1 retints snow-classified echoes pale cyan/white. */
function isRainViewerSnowTint(r, g, b, a) {
  return (a || 0) >= 8
    && (b || 0) >= 220
    && (g || 0) >= 220
    && (r || 0) >= 160
    && (r || 0) < 240
    && Math.abs((g || 0) - (b || 0)) <= 20;
}

function rainViewerGridBBox(latitudes, longitudes) {
  let minLat = Infinity;
  let maxLat = -Infinity;
  let minLon = Infinity;
  let maxLon = -Infinity;
  for (let index = 0; index < latitudes.length; index += 1) {
    const lat = latitudes[index];
    const lon = longitudes[index];
    if (!Number.isFinite(lat) || !Number.isFinite(lon)) continue;
    if (lat < minLat) minLat = lat;
    if (lat > maxLat) maxLat = lat;
    if (lon < minLon) minLon = lon;
    if (lon > maxLon) maxLon = lon;
  }
  if (!Number.isFinite(minLat) || !Number.isFinite(maxLat) || !Number.isFinite(minLon) || !Number.isFinite(maxLon)) {
    throw new Error("RainViewer grid has no finite lat/lon");
  }
  return { minLat, maxLat, minLon, maxLon };
}

function chooseRainViewerZoom(bbox, maxTiles) {
  // Prefer denser UK coverage (z=7 ≈ 40 tiles) when under the cap; else z=6 / z=5.
  for (const zoom of [7, 6, 5]) {
    if (zoom > LIVE_WEATHER_RAINVIEWER_MAX_Z) continue;
    const range = rainViewerTileRange(bbox, zoom);
    const count = (range.maxX - range.minX + 1) * (range.maxY - range.minY + 1);
    if (count <= maxTiles) return zoom;
  }
  return 5;
}

function rainViewerTileRange(bbox, zoom) {
  const nw = wgs84ToTileXY(bbox.minLon, bbox.maxLat, zoom);
  const se = wgs84ToTileXY(bbox.maxLon, bbox.minLat, zoom);
  const maxIndex = (2 ** zoom) - 1;
  return {
    minX: Math.max(0, Math.min(nw.x, se.x)),
    maxX: Math.min(maxIndex, Math.max(nw.x, se.x)),
    minY: Math.max(0, Math.min(nw.y, se.y)),
    maxY: Math.min(maxIndex, Math.max(nw.y, se.y)),
  };
}

function wgs84ToTileXY(lon, lat, zoom) {
  const n = 2 ** zoom;
  const x = Math.floor((lon + 180) / 360 * n);
  const latRad = lat * Math.PI / 180;
  const y = Math.floor((1 - Math.log(Math.tan(latRad) + 1 / Math.cos(latRad)) / Math.PI) / 2 * n);
  return { x, y };
}

function wgs84ToWebMercatorPixel(lon, lat, n, tileSize) {
  const x = (lon + 180) / 360 * n * tileSize;
  const latRad = lat * Math.PI / 180;
  const y = (1 - Math.log(Math.tan(latRad) + 1 / Math.cos(latRad)) / Math.PI) / 2 * n * tileSize;
  return { x, y };
}

async function loadRainViewerTile(url) {
  const response = await fetch(url, { cache: "force-cache" });
  if (!response.ok) throw new Error(`RainViewer tile ${response.status}: ${url}`);
  const blob = await response.blob();
  if (typeof createImageBitmap === "function") {
    return createImageBitmap(blob);
  }
  return new Promise((resolve, reject) => {
    const image = new Image();
    image.onload = () => resolve(image);
    image.onerror = () => reject(new Error(`Failed to decode RainViewer tile ${url}`));
    image.src = URL.createObjectURL(blob);
  });
}

function rainViewerIntensityToMm(r, g, b, a) {
  if ((a || 0) < 8) return 0;
  let intensity;
  if ((r || 0) >= 200 && (b || 0) <= 80) {
    const t = 1 - Math.max(0, Math.min(1, (g || 0) / 255));
    intensity = 0.62 + 0.38 * t;
  } else {
    intensity = 0.62 * Math.max(g || 0, b || 0) / 255;
  }
  // Met Office–aligned piecewise mm/h (scheme-2 colour proxy, not gauge rainfall).
  const stopsI = [0, 0.15, 0.25, 0.35, 0.45, 0.55, 0.65, 0.80, 1.0];
  const stopsMm = [0, 0.40, 0.75, 1.50, 3.00, 6.00, 12.0, 24.0, 40.0];
  const x = Math.max(0, Math.min(1, intensity));
  for (let i = 1; i < stopsI.length; i += 1) {
    if (x <= stopsI[i]) {
      const x0 = stopsI[i - 1];
      const x1 = stopsI[i];
      const y0 = stopsMm[i - 1];
      const y1 = stopsMm[i];
      const t = (x - x0) / Math.max(1e-6, x1 - x0);
      return Math.min(LIVE_WEATHER_PRECIPITATION_MAX_MM, y0 + t * (y1 - y0));
    }
  }
  return LIVE_WEATHER_PRECIPITATION_MAX_MM;
}

async function fetchOpenMeteoOmWeather(config) {
  const provider = config?.tile_provider;
  if (!provider || provider.kind !== "openmeteo-om") throw new Error("Open-Meteo OM tile provider is not configured");
  const library = await loadOpenMeteoWeatherMapLayer(provider);
  const reader = openMeteoOmFileReader(library);
  const domainGrid = openMeteoDomainGrid(library, provider);
  const grid = config.grid;
  const total = Number(grid.rows) * Number(grid.columns);
  const latitudes = Array.from(grid.latitudes || [], (value) => Number(value));
  const longitudes = Array.from(grid.longitudes || [], (value) => Number(value));
  const precipVar = provider.variables?.downfall_coverage || "precipitation";
  const snowVar = provider.variables?.snowfall || "snowfall";
  let timeStep = String(provider.time_step || LIVE_WEATHER_OPEN_METEO_TIME_STEP).trim();
  let precipFile;
  try {
    precipFile = await resolveOpenMeteoOmFile(provider, precipVar, timeStep, library);
  } catch (error) {
    if (timeStep === LIVE_WEATHER_OPEN_METEO_TIME_STEP_FALLBACK) throw error;
    console.warn(`[hoverpreview] OM resolve failed for ${timeStep}; retrying ${LIVE_WEATHER_OPEN_METEO_TIME_STEP_FALLBACK}`, error);
    timeStep = LIVE_WEATHER_OPEN_METEO_TIME_STEP_FALLBACK;
    precipFile = await resolveOpenMeteoOmFile(provider, precipVar, timeStep, library);
  }
  const downfall = await sampleOpenMeteoOmGrid(reader, domainGrid, precipFile, latitudes, longitudes, total);

  let snowfall;
  try {
    const snowFile = await resolveOpenMeteoOmFile(provider, snowVar, timeStep, library);
    snowfall = await sampleOpenMeteoOmGrid(reader, domainGrid, snowFile, latitudes, longitudes, total);
    if (!liveWeatherValuesHaveSignal(snowfall)) {
      throw new Error("snowfall variable has no signal");
    }
  } catch (error) {
    console.warn("[hoverpreview] OM snowfall failed or empty; trying snowfall_water_equivalent", error);
    const sweFile = await resolveOpenMeteoOmFile(provider, "snowfall_water_equivalent", timeStep, library);
    snowfall = await sampleOpenMeteoOmGrid(reader, domainGrid, sweFile, latitudes, longitudes, total);
  }
  return { downfall_coverage: downfall, snowfall };
}

function openMeteoPad2(value) {
  return String(Math.trunc(Number(value) || 0)).padStart(2, "0");
}

function openMeteoTimeStepTargetDate(timeStep, now = new Date()) {
  const date = new Date(now.getTime());
  const match = String(timeStep || "").trim().match(/^(current_time|valid_times)(_)?(\+|-)?(.*)?$/);
  if (!match) return date;
  const [, capture, , modifier, amountAndUnit] = match;
  if (capture !== "current_time" || !amountAndUnit) return date;
  const parts = amountAndUnit.match(/[a-zA-Z]+|[0-9]+/g);
  if (!parts?.length) return date;
  const signed = (modifier === "-" ? -1 : 1) * Number(parts[0]);
  if (!Number.isFinite(signed) || signed === 0) return date;
  const unit = parts[1];
  if (unit === "H") date.setHours(date.getHours() + signed);
  else if (unit === "M") date.setMinutes(date.getMinutes() + signed);
  else if (unit === "d") date.setDate(date.getDate() + signed);
  else if (unit === "m") date.setMonth(date.getMonth() + signed);
  return date;
}

function pickClosestOpenMeteoValidTime(validTimes, target) {
  let best = null;
  let bestDiff = Infinity;
  const targetMs = target.getTime();
  for (const entry of validTimes || []) {
    const candidate = new Date(entry);
    const ms = candidate.getTime();
    if (!Number.isFinite(ms)) continue;
    const diff = Math.abs(ms - targetMs);
    if (diff < bestDiff) {
      bestDiff = diff;
      best = candidate;
    }
  }
  return best;
}

function openMeteoDeltaTimeHours(library, validTime, validTimes) {
  if (typeof library?.deltaTimeHoursAt === "function") {
    const step = library.deltaTimeHoursAt(validTime, validTimes);
    if (Number.isFinite(step) && step > 0) return step;
  }
  const times = (validTimes || [])
    .map((entry) => new Date(entry).getTime())
    .filter((ms) => Number.isFinite(ms))
    .sort((a, b) => a - b);
  const index = times.indexOf(validTime.getTime());
  if (index < 0 || times.length < 2) return 1;
  const stepMs = index === 0 ? times[1] - times[0] : times[index] - times[index - 1];
  const hours = stepMs / 3_600_000;
  return Number.isFinite(hours) && hours > 0 ? hours : 1;
}

async function resolveOpenMeteoOmFile(provider, variable, timeStep, library) {
  const base = String(provider.data_base_url || LIVE_WEATHER_OPEN_METEO_MAP_TILES_BASE_URL).replace(/\/+$/, "");
  const domain = String(provider.domain || LIVE_WEATHER_OPEN_METEO_DOMAIN);
  const metaUrl = new URL(`${base}/${encodeURIComponent(domain)}/latest.json`);
  metaUrl.searchParams.set("variable", String(variable));
  const step = String(timeStep || "").trim();
  if (step) metaUrl.searchParams.set("time_step", step);
  const response = await fetch(metaUrl.href);
  if (!response.ok) throw new Error(`Failed to fetch ${metaUrl.href}: ${response.status}`);
  const meta = await response.json();
  const reference = new Date(meta.reference_time);
  if (!Number.isFinite(reference.getTime())) throw new Error("Open-Meteo latest.json missing reference_time");
  const validTimes = Array.isArray(meta.valid_times) ? meta.valid_times : [];
  const target = openMeteoTimeStepTargetDate(step);
  const valid = pickClosestOpenMeteoValidTime(validTimes, target) || target;
  const fileTime = new Date(valid);
  fileTime.setUTCMinutes(0, 0, 0);
  const runFolder = `${reference.getUTCFullYear()}/${openMeteoPad2(reference.getUTCMonth() + 1)}/${openMeteoPad2(reference.getUTCDate())}/${openMeteoPad2(reference.getUTCHours())}00Z`;
  const fileName = `${fileTime.getUTCFullYear()}-${openMeteoPad2(fileTime.getUTCMonth() + 1)}-${openMeteoPad2(fileTime.getUTCDate())}T${openMeteoPad2(fileTime.getUTCHours())}00.om`;
  return {
    httpsOmUrl: `${base}/${domain}/${runFolder}/${fileName}`,
    variable: String(variable),
    deltaTimeHours: openMeteoDeltaTimeHours(library, fileTime, validTimes),
  };
}

function openMeteoOmFileReader(library) {
  if (typeof library?.getProtocolInstance === "function" && library?.defaultOmProtocolSettings) {
    const instance = library.getProtocolInstance(library.defaultOmProtocolSettings);
    if (instance?.omFileReader?.readVariable) return instance.omFileReader;
  }
  if (library?.omFileReader?.readVariable) return library.omFileReader;
  throw new Error("Open-Meteo weather-map-layer did not expose omFileReader.readVariable");
}

function openMeteoDomainGrid(library, provider) {
  const domainValue = String(provider.domain || LIVE_WEATHER_OPEN_METEO_DOMAIN);
  const domains = Array.isArray(library?.domainOptions) ? library.domainOptions : [];
  const domain = domains.find((entry) => entry?.value === domainValue);
  if (!domain?.grid || typeof library?.GridFactory?.create !== "function") {
    throw new Error(`Open-Meteo domain grid unavailable for ${domainValue}`);
  }
  return {
    domain,
    grid: library.GridFactory.create(domain.grid, null),
  };
}

async function sampleOpenMeteoOmGrid(reader, domainGrid, resolved, latitudes, longitudes, total) {
  const controller = new AbortController();
  const data = await reader.readVariable(
    resolved.httpsOmUrl,
    resolved.variable,
    null,
    controller.signal,
    { deltaTimeHours: resolved.deltaTimeHours, domain: domainGrid.domain }
  );
  const field = data?.values;
  if (!field || typeof field.length !== "number") {
    throw new Error("Open-Meteo readVariable returned no values");
  }
  const values = new Float32Array(total);
  const grid = domainGrid.grid;
  for (let start = 0; start < total; start += LIVE_WEATHER_SAMPLE_BATCH_POINTS) {
    const end = Math.min(total, start + LIVE_WEATHER_SAMPLE_BATCH_POINTS);
    for (let index = start; index < end; index += 1) {
      const latitude = latitudes[index];
      const longitude = longitudes[index];
      if (!Number.isFinite(latitude) || !Number.isFinite(longitude)) continue;
      values[index] = clampPrecipitationMm(grid.getInterpolatedValue(field, latitude, longitude, "linear"));
    }
    // Yield between chunks so pointer/zoom events are not starved by a dense UK grid.
    if (end < total) await yieldToBrowser();
  }
  return values;
}

function liveWeatherValuesHaveSignal(values) {
  for (let index = 0; index < values.length; index += 1) {
    if ((Number(values[index]) || 0) >= 0.05) return true;
  }
  return false;
}

async function loadOpenMeteoWeatherMapLayer(providerOrUrl) {
  if (openMeteoWeatherMapLayerPromise) return openMeteoWeatherMapLayerPromise;
  const provider = typeof providerOrUrl === "string" ? { script_url: providerOrUrl } : (providerOrUrl || {});
  openMeteoWeatherMapLayerPromise = (async () => {
    const mjsUrl = provider.mjs_url || LIVE_WEATHER_OPEN_METEO_LAYER_MJS_URL;
    try {
      const mod = await import(/* webpackIgnore: true */ mjsUrl);
      if (mod?.getProtocolInstance && mod?.GridFactory && mod?.defaultOmProtocolSettings && mod?.domainOptions) {
        return mod;
      }
    } catch (error) {
      console.warn("[hoverpreview] weather-map-layer 0.3.2 ESM import failed; falling back to 0.0.19 UMD", error);
    }
    if (globalThis.OMWeatherMapLayer?.getProtocolInstance && globalThis.OMWeatherMapLayer?.GridFactory) {
      return globalThis.OMWeatherMapLayer;
    }
    await loadScript(provider.script_url || LIVE_WEATHER_OPEN_METEO_LAYER_SCRIPT_URL);
    const library = globalThis.OMWeatherMapLayer;
    if (!library?.getProtocolInstance || !library?.GridFactory || !library?.defaultOmProtocolSettings) {
      throw new Error("Open-Meteo weather-map-layer did not expose the bulk OM reader API");
    }
    return library;
  })();
  return openMeteoWeatherMapLayerPromise;
}

function loadScript(src) {
  return new Promise((resolve, reject) => {
    const href = new URL(src, location.href).href;
    const existing = document.querySelector(`script[data-hoverpreview-script="${cssEscape(href)}"]`);
    if (existing) {
      if (existing.dataset.loaded === "true") {
        resolve();
        return;
      }
      existing.addEventListener("load", resolve, { once: true });
      existing.addEventListener("error", () => reject(new Error(`Failed to load ${href}`)), { once: true });
      return;
    }
    const script = document.createElement("script");
    script.src = href;
    script.async = true;
    script.dataset.hoverpreviewScript = href;
    script.addEventListener("load", () => {
      script.dataset.loaded = "true";
      resolve();
    }, { once: true });
    script.addEventListener("error", () => reject(new Error(`Failed to load ${href}`)), { once: true });
    document.head.append(script);
  });
}

function cssEscape(value) {
  if (globalThis.CSS?.escape) return globalThis.CSS.escape(String(value));
  return String(value).replace(/["\\]/g, "\\$&");
}

function liveWeatherPlaceholder(latitude, longitude) {
  return {
    latitude,
    longitude,
    current: {
      precipitation: 0,
      snowfall: 0,
    },
  };
}

async function fetchOpenMeteoWeather(config) {
  const baseUrl = String(config.api_base_url || "https://api.open-meteo.com/v1/forecast");
  const model = String(config.weather_model || "auto").trim();
  let batchPoints = Math.min(
    LIVE_WEATHER_BATCH_POINTS,
    Math.max(1, Number(config.batch_points) || LIVE_WEATHER_BATCH_POINTS)
  );
  const { latitudes, longitudes } = forecastApiWeatherGrid(config);
  applyForecastGridToConfig(config, latitudes, longitudes);
  const cached = readLiveWeatherForecastCache(config, latitudes.length);
  if (cached) return cached;
  const results = [];
  const failures = [];
  let rateLimited = false;
  for (let start = 0; start < latitudes.length; ) {
    const end = Math.min(latitudes.length, start + batchPoints);
    const batchLatitudes = latitudes.slice(start, end);
    const batchLongitudes = longitudes.slice(start, end);
    const url = new URL(baseUrl, location.href);
    url.searchParams.set("latitude", batchLatitudes.map((value) => value.toFixed(6)).join(","));
    url.searchParams.set("longitude", batchLongitudes.map((value) => value.toFixed(6)).join(","));
    url.searchParams.set("current", "precipitation,snowfall");
    url.searchParams.set("forecast_hours", "1");
    url.searchParams.set("timezone", "GMT");
    url.searchParams.set("timeformat", "unixtime");
    if (model && model.toLowerCase() !== "auto") {
      url.searchParams.set("models", model);
    }
    try {
      const payload = await fetchOpenMeteoBatch(url);
      results.push(...payload);
      start = end;
    } catch (error) {
      failures.push(error);
      const is429 = /\b429\b/.test(String(error?.message || error));
      if (is429) {
        rateLimited = true;
        batchPoints = Math.max(1, Math.floor(batchPoints / 2));
        console.warn(`[hoverpreview] Open-Meteo 429 — cooldown ${LIVE_WEATHER_RATE_LIMIT_COOLDOWN_MS}ms, batch_points=${batchPoints}`, error);
        await delay(LIVE_WEATHER_RATE_LIMIT_COOLDOWN_MS);
        // Retry same window once at the reduced batch size before placeholder-filling.
        try {
          const retryUrl = new URL(baseUrl, location.href);
          const retryLats = latitudes.slice(start, Math.min(latitudes.length, start + batchPoints));
          const retryLons = longitudes.slice(start, Math.min(longitudes.length, start + batchPoints));
          retryUrl.searchParams.set("latitude", retryLats.map((value) => value.toFixed(6)).join(","));
          retryUrl.searchParams.set("longitude", retryLons.map((value) => value.toFixed(6)).join(","));
          retryUrl.searchParams.set("current", "precipitation,snowfall");
          retryUrl.searchParams.set("forecast_hours", "1");
          retryUrl.searchParams.set("timezone", "GMT");
          retryUrl.searchParams.set("timeformat", "unixtime");
          if (model && model.toLowerCase() !== "auto") {
            retryUrl.searchParams.set("models", model);
          }
          const payload = await fetchOpenMeteoBatch(retryUrl);
          results.push(...payload);
          start += retryLats.length;
          continue;
        } catch (retryError) {
          failures.push(retryError);
        }
      }
      console.warn("[hoverpreview] Open-Meteo weather batch failed; rendering remaining successful batches", error);
      for (let index = 0; index < batchLatitudes.length; index += 1) {
        results.push(liveWeatherPlaceholder(batchLatitudes[index], batchLongitudes[index]));
      }
      start = end;
    }
    if (start < latitudes.length) {
      const pace = rateLimited ? LIVE_WEATHER_RATE_LIMIT_COOLDOWN_MS / 4 : LIVE_WEATHER_BATCH_DELAY_MS;
      await delay(pace);
    }
  }
  if (failures.length) {
    console.warn(`[hoverpreview] Open-Meteo weather overlay used ${failures.length} placeholder batch(es) after rate-limit or network failures`);
  } else {
    writeLiveWeatherForecastCache(config, results);
  }
  return results;
}

function applyForecastGridToConfig(config, latitudes, longitudes) {
  config.grid = {
    ...config.grid,
    latitudes,
    longitudes,
    columns: Number(config._forecastColumns || config.grid.columns),
    rows: Number(config._forecastRows || config.grid.rows),
  };
}

function forecastApiWeatherGrid(config) {
  const sourceLats = Array.from(config.grid.latitudes || [], (value) => Number(value));
  const sourceLons = Array.from(config.grid.longitudes || [], (value) => Number(value));
  const sourceColumns = Math.max(1, Number(config.grid.columns) || 1);
  const sourceRows = Math.max(1, Number(config.grid.rows) || Math.floor(sourceLats.length / sourceColumns) || 1);
  const targetColumns = Math.min(sourceColumns, LIVE_WEATHER_FORECAST_GRID_COLUMNS);
  if (targetColumns >= sourceColumns || sourceLats.length !== sourceColumns * sourceRows) {
    config._forecastColumns = sourceColumns;
    config._forecastRows = sourceRows;
    return { latitudes: sourceLats, longitudes: sourceLons };
  }
  const targetRows = Math.max(2, Math.round(targetColumns * sourceRows / sourceColumns));
  const latitudes = [];
  const longitudes = [];
  for (let row = 0; row < targetRows; row += 1) {
    const sourceRow = Math.min(sourceRows - 1, Math.round(row * (sourceRows - 1) / Math.max(1, targetRows - 1)));
    for (let col = 0; col < targetColumns; col += 1) {
      const sourceCol = Math.min(sourceColumns - 1, Math.round(col * (sourceColumns - 1) / Math.max(1, targetColumns - 1)));
      const index = sourceRow * sourceColumns + sourceCol;
      latitudes.push(sourceLats[index]);
      longitudes.push(sourceLons[index]);
    }
  }
  config._forecastColumns = targetColumns;
  config._forecastRows = targetRows;
  return { latitudes, longitudes };
}

function liveWeatherForecastCacheKey(config, pointCount) {
  const hourBucket = Math.floor(Date.now() / LIVE_WEATHER_REFRESH_MS);
  const columns = config._forecastColumns || config.grid?.columns || 0;
  const rows = config._forecastRows || config.grid?.rows || 0;
  return `hoverpreview:om-forecast:v1:${hourBucket}:${columns}x${rows}:${pointCount}`;
}

function readLiveWeatherForecastCache(config, pointCount) {
  try {
    const raw = sessionStorage.getItem(liveWeatherForecastCacheKey(config, pointCount));
    if (!raw) return null;
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed) || parsed.length !== pointCount) return null;
    return parsed;
  } catch {
    return null;
  }
}

function writeLiveWeatherForecastCache(config, results) {
  try {
    sessionStorage.setItem(liveWeatherForecastCacheKey(config, results.length), JSON.stringify(results));
  } catch {
    // Ignore quota / private-mode failures.
  }
}

async function fetchOpenMeteoBatch(url) {
  let lastError = null;
  for (let attempt = 0; attempt <= LIVE_WEATHER_MAX_RETRIES; attempt += 1) {
    const response = await fetch(url.href, { cache: "no-store" });
    if (response.ok) {
      const payload = await response.json();
      if (!Array.isArray(payload)) throw new Error(`Expected Open-Meteo multi-location response array, got ${typeof payload}`);
      return payload;
    }

    lastError = new Error(`${response.status} ${response.statusText}`);
    if (response.status !== 429 || attempt >= LIVE_WEATHER_MAX_RETRIES) throw lastError;
    await delay(openMeteoRetryDelay(response, attempt));
  }
  throw lastError || new Error("Open-Meteo request failed");
}

function openMeteoRetryDelay(response, attempt) {
  const retryAfter = Number(response.headers.get("Retry-After"));
  if (Number.isFinite(retryAfter) && retryAfter > 0) {
    return Math.min(60_000, retryAfter * 1000);
  }
  return Math.min(60_000, LIVE_WEATHER_RETRY_BASE_DELAY_MS * 2 ** attempt);
}

function delay(ms) {
  return new Promise((resolve) => window.setTimeout(resolve, Math.max(0, Number(ms) || 0)));
}

function yieldToBrowser() {
  if (typeof window.requestAnimationFrame === "function") {
    return new Promise((resolve) => window.requestAnimationFrame(() => resolve()));
  }
  return delay(0);
}

function decodeLiveWeatherMetrics(config, payloads) {
  const total = Number(config?.grid?.rows) * Number(config?.grid?.columns);
  const downfall = new Float32Array(total);
  const snowfall = new Float32Array(total);
  payloads.forEach((location, index) => {
    const current = location?.current || {};
    downfall[index] = clampPrecipitationMm(current.precipitation);
    snowfall[index] = clampPrecipitationMm(current.snowfall);
  });
  return { downfall_coverage: downfall, snowfall };
}

function clampPrecipitationMm(value) {
  const number = Number(value);
  if (!Number.isFinite(number)) return 0;
  return Math.max(0, number);
}

async function createLiveWeatherMetric(metricName, values, columns, rows) {
  const canvas = document.createElement("canvas");
  canvas.width = Math.max(1, columns);
  canvas.height = Math.max(1, rows);
  const ctx = canvas.getContext("2d", { willReadFrequently: true });
  const imageData = ctx.createImageData(canvas.width, canvas.height);
  for (let start = 0; start < values.length; start += LIVE_WEATHER_RASTER_BATCH_POINTS) {
    const end = Math.min(values.length, start + LIVE_WEATHER_RASTER_BATCH_POINTS);
    for (let index = start; index < end; index += 1) {
      const base = index * 4;
      const value = values[index];
      const rgba = metricName === "snowfall" ? liveSnowfallColor(value) : livePrecipitationColor(value);
      imageData.data[base + 0] = rgba[0];
      imageData.data[base + 1] = rgba[1];
      imageData.data[base + 2] = rgba[2];
      imageData.data[base + 3] = rgba[3];
    }
    if (end < values.length) await yieldToBrowser();
  }
  ctx.putImageData(imageData, 0, 0);
  return { metricName, values, columns, rows, canvas };
}

function livePrecipitationColor(value) {
  const amount = Number(value) || 0;
  if (amount < 0.05) return [0, 0, 0, 0];
  // Met Office rainfall-rate legend bins (approx colours).
  const stops = [
    [0.25, 40, 90, 200, 90],
    [0.75, 50, 130, 220, 120],
    [1.5, 40, 190, 220, 150],
    [3, 40, 200, 80, 170],
    [6, 255, 220, 0, 190],
    [12, 255, 140, 0, 210],
    [24, 230, 40, 30, 230],
    [40, 140, 0, 40, 245],
  ];
  return interpolateWeatherStops(Math.min(LIVE_WEATHER_PRECIPITATION_MAX_MM, amount), stops);
}

function liveSnowfallColor(value) {
  const amount = Number(value) || 0;
  if (amount < 0.05) return [0, 0, 0, 0];
  const stops = [
    [0.05, 230, 240, 255, 48],
    [0.11, 210, 225, 255, 72],
    [0.45, 185, 210, 250, 104],
    [0.95, 160, 195, 245, 132],
    [2, 140, 180, 240, 158],
    [4.95, 120, 165, 235, 178],
    [7.45, 105, 150, 230, 198],
    [10, 95, 140, 225, 216],
    [15, 85, 130, 220, 232],
    [20, 75, 120, 215, 242],
    [25, 65, 110, 210, 250],
    [30, 55, 100, 205, 255],
  ];
  return interpolateWeatherStops(Math.min(LIVE_WEATHER_PRECIPITATION_MAX_MM, amount), stops);
}

function interpolateWeatherStops(value, stops) {
  if (value <= stops[0][0]) return stops[0].slice(1);
  for (let index = 1; index < stops.length; index += 1) {
    const previous = stops[index - 1];
    const next = stops[index];
    if (value <= next[0]) {
      const ratio = (value - previous[0]) / Math.max(0.000001, next[0] - previous[0]);
      return [
        Math.round(previous[1] + (next[1] - previous[1]) * ratio),
        Math.round(previous[2] + (next[2] - previous[2]) * ratio),
        Math.round(previous[3] + (next[3] - previous[3]) * ratio),
        Math.round(previous[4] + (next[4] - previous[4]) * ratio),
      ];
    }
  }
  return stops[stops.length - 1].slice(1);
}

function animalsListUrls(manifest) {
  const params = new URLSearchParams(location.search);
  const queryValue = params.get("animals");
  const urls = [];
  const add = (value, base) => {
    if (!value) return;
    const href = new URL(value, base || location.href).href;
    if (!urls.some((url) => url.href === href)) urls.push(new URL(href));
  };

  add(queryValue, location.href);
  add(manifest.animals_file, state.baseUrl || location.href);
  add(manifest.animals?.file, state.baseUrl || location.href);
  add(DEFAULT_ANIMALS_LIST, location.href);
  add(DEFAULT_ANIMALS_LIST, state.baseUrl || location.href);

  return urls;
}

async function ensureAnimalsListLoaded(manifest) {
  if (state.animalsLoaded) return;
  if (state.animalsLoading) return state.animalsLoading;
  state.animalsLoading = loadAnimalsList(manifest).finally(() => {
    state.animalsLoading = null;
  });
  return state.animalsLoading;
}

async function loadAnimalsList(manifest) {
  // Use a built-in list immediately so the hover UI works even when this page is
  // served from a wrapper path that cannot fetch ./animals.txt. A fetched
  // animals.txt still overrides this fallback below.
  state.animals = parseAnimalsList(DEFAULT_ANIMALS_TEXT);
  state.animalsLoaded = state.animals.size > 0;
  state.animalsLoadError = null;

  const urls = animalsListUrls(manifest);
  let lastError = null;

  for (const url of urls) {
    try {
      const response = await fetch(url.href, { cache: "no-cache" });
      if (!response.ok) throw new Error(`${response.status} ${response.statusText}`);
      const text = await response.text();
      const fetchedAnimals = parseAnimalsList(text);
      state.animals = new Map([...parseAnimalsList(DEFAULT_ANIMALS_TEXT), ...fetchedAnimals]);
      state.animalsLoaded = state.animals.size > 0;
      state.animalsLoadError = null;
      console.info(`[hoverpreview] Loaded ${fetchedAnimals.size} animal keys from ${url.href} (${state.animals.size} keys including built-in aliases)`);
      refreshStatus();
      return;
    } catch (error) {
      lastError = error;
      debugAnimals("Could not load animal list candidate", { url: url.href, error });
    }
  }

  state.animalsLoadError = lastError;
  console.warn(`[hoverpreview] Could not load animal list from any candidate; using built-in animal list`, urls.map((url) => url.href), lastError);
  refreshStatus();
}

function parseAnimalsList(text) {
  const rules = new Map();
  const lines = String(text || "").split(/\r?\n/);

  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (!line || line.startsWith("#")) continue;

    const equalsIndex = line.indexOf("=");
    const colonIndex = line.lastIndexOf(":");
    const splitAt = equalsIndex >= 0 ? equalsIndex : colonIndex;
    if (splitAt < 0) continue;

    const keyText = line.slice(0, splitAt).trim();
    const animalText = line.slice(splitAt + 1).trim();
    if (!keyText || !animalText) continue;

    for (const alias of keyText.split("|")) {
      for (const key of animalKeyVariants(alias)) {
        if (key) rules.set(key, animalText);
      }
    }
  }

  return rules;
}

function animalsForSample(sample, candidates = []) {
  if (!hasEnabledAnimalLayer()) return "—";
  ensureAnimalsListLoaded(state.manifest).catch(() => undefined);
  if (!state.animalsLoaded || !state.animals.size) return "—";

  const allCandidates = [];
  const addCandidate = (value) => {
    if (value === undefined || value === null || value === "") return;
    allCandidates.push(value);
  };

  // Simple source of truth: the animals list corresponds to the vegetation class
  // under the cursor. Read the vegetation/landcover/biome sample layer directly
  // and try both its numeric class ID and its manifest class name/aliases.
  const animalSourceEntries = Array.from(state.layers.values())
    .filter((entry) => isAnimalSourceLayer(entry.layer))
    .sort((a, b) => animalSourcePriority(a.layer) - animalSourcePriority(b.layer));
  for (const entry of animalSourceEntries) {
    for (const candidate of animalCandidatesFromLayer(entry.layer.name, sample.imageX, sample.imageY)) {
      addCandidate(candidate);
    }
  }

  // Secondary source: values collected while the status text was built.
  for (const candidate of candidates) addCandidate(candidate);
  for (const field of [
    "vegetation", "vegetationClass", "vegetationClassId", "vegetationId", "vegetationName",
    "biome", "biomeId", "biomeName", "landcover", "landcoverClass", "label"
  ]) {
    addCandidate(sample?.[field]);
  }

  for (const candidate of allCandidates) {
    for (const key of animalKeyVariants(candidate)) {
      const animals = state.animals.get(key);
      if (animals) {
        debugAnimals("Matched animals", { candidate, key, animals });
        return animals;
      }
    }
  }

  debugAnimals("No animals match", { candidates: allCandidates, keys: allCandidates.flatMap(animalKeyVariants), loadedKeys: Array.from(state.animals.keys()) });
  return "—";
}

function animalSourcePriority(layer) {
  const name = normaliseAnimalKey(layer?.name || "");
  if (name.includes("biome_region") || name === "biome" || name === "biomes") return 0;
  if (name.includes("vegetation") || name.includes("landcover") || name.includes("land_cover")) return 1;
  return 2;
}

function animalCandidatesFromLayer(layerName, imageX, imageY) {
  const candidates = [];
  const add = (value) => {
    if (value === undefined || value === null || value === "") return;
    candidates.push(value);
  };

  const rawValue = samplePixel(layerName, imageX, imageY);
  if (rawValue !== undefined && rawValue !== null) {
    for (const candidate of classCandidateValues(layerName, rawValue)) add(candidate);
  }

  // If the sample image is colour-coded rather than raw U8 class IDs, the red
  // channel alone is not the vegetation class. Match the full sampled colour to
  // the manifest's class colours and then use that class ID/name.
  const rgba = samplePixelRgba(layerName, imageX, imageY);
  for (const classId of classIdsForSampleColor(layerName, rgba)) {
    for (const candidate of classCandidateValues(layerName, classId)) add(candidate);
  }

  return candidates;
}

function classIdsForSampleColor(layerName, rgba) {
  if (!rgba) return [];
  const matches = [];
  const seen = new Set();

  for (const key of classManifestKeys(layerName)) {
    const classes = state.manifest?.[key]?.classes || {};
    for (const [classId, info] of Object.entries(classes)) {
      const color = parseClassColor(info?.color || info?.colour || info?.hex);
      if (!color) continue;
      const distance = Math.abs(color[0] - rgba[0]) + Math.abs(color[1] - rgba[1]) + Math.abs(color[2] - rgba[2]);
      if (distance <= 6 && !seen.has(classId)) {
        seen.add(classId);
        matches.push(classId);
      }
    }
  }

  return matches;
}

function parseClassColor(value) {
  const text = String(value || "").trim();
  if (!text) return null;

  const hex = text.startsWith("#") ? text.slice(1) : text;
  if (/^[0-9a-fA-F]{6}$/.test(hex)) {
    return [
      Number.parseInt(hex.slice(0, 2), 16),
      Number.parseInt(hex.slice(2, 4), 16),
      Number.parseInt(hex.slice(4, 6), 16),
    ];
  }

  const rgb = text.match(/rgba?\((\d+)\s*,\s*(\d+)\s*,\s*(\d+)/i);
  if (rgb) return [Number(rgb[1]), Number(rgb[2]), Number(rgb[3])];

  return null;
}

function normaliseAnimalKey(value) {
  return String(value ?? "")
    .trim()
    .toLowerCase()
    .replace(/^#/, "")
    .replace(/&/g, "and")
    .replace(/[-\s]+/g, "_")
    .replace(/[^a-z0-9:_]+/g, "_")
    .replace(/_+/g, "_")
    .replace(/^_+|_+$/g, "");
}

function animalKeyVariants(value) {
  const base = normaliseAnimalKey(value);
  const variants = new Set();

  if (base) variants.add(base);

  const colon = base.indexOf(":");
  if (colon >= 0 && colon + 1 < base.length) {
    variants.add(base.slice(colon + 1));
  }

  return Array.from(variants);
}

function debugAnimals(message, details) {
  if (window.localStorage?.getItem("ukgeo.debugAnimals") === "1") {
    console.debug(`[hoverpreview] ${message}`, details);
  }
}

function refreshStatus() {
  if (!state.lastStatusPoint) return;
  updateStatus({
    clientX: state.lastStatusPoint.clientX,
    clientY: state.lastStatusPoint.clientY,
  });
}

function updateMeasurement(event) {
  const start = state.measureStart;
  const current = sampleFromEvent(event);
  if (!start || !current) {
    clearMeasurement();
    return;
  }
  if (Math.abs(current.clientX - start.clientX) + Math.abs(current.clientY - start.clientY) >= 4) state.measureMoved = true;
  if (!state.measureMoved) return;
  const line = ensureMeasurement();
  const dx = current.minecraftX - start.minecraftX;
  const dz = current.minecraftZ - start.minecraftZ;
  const distance = Math.hypot(dx, dz);
  const heightDelta = Number.isFinite(current.minecraftHeight) && Number.isFinite(start.minecraftHeight)
    ? `, dh ${current.minecraftHeight - start.minecraftHeight} blocks`
    : "";
  const label = `${distance.toFixed(1)} blocks (${dx}, ${dz}${heightDelta})`;
  drawMeasurement(line, start.imageX, start.imageY, current.imageX, current.imageY, label);
}

function updateMeasurementOverlay() {
  if (!state.measure || !state.measureMoved || !state.measureStart) return;
  const line = state.measure.querySelector("line");
  if (!line) return;
  const x2 = Number(line.dataset.imageX2);
  const y2 = Number(line.dataset.imageY2);
  if (!Number.isFinite(x2) || !Number.isFinite(y2)) return;
  drawMeasurement(line, state.measureStart.imageX, state.measureStart.imageY, x2, y2, line.nextElementSibling.textContent);
}

function drawMeasurement(line, imageX1, imageY1, imageX2, imageY2, label) {
  line.dataset.imageX2 = String(imageX2);
  line.dataset.imageY2 = String(imageY2);
  const startPoint = imageToViewer(imageX1, imageY1);
  const endPoint = imageToViewer(imageX2, imageY2);
  line.setAttribute("x1", startPoint.x);
  line.setAttribute("y1", startPoint.y);
  line.setAttribute("x2", endPoint.x);
  line.setAttribute("y2", endPoint.y);
  line.nextElementSibling.setAttribute("x", (startPoint.x + endPoint.x) / 2);
  line.nextElementSibling.setAttribute("y", (startPoint.y + endPoint.y) / 2 - 8);
  line.nextElementSibling.textContent = label;
}

function ensureMeasurement() {
  if (state.measure) return state.measure.querySelector("line");
  const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
  svg.classList.add("measure-overlay");
  svg.setAttribute("width", "100%");
  svg.setAttribute("height", "100%");
  const line = document.createElementNS("http://www.w3.org/2000/svg", "line");
  line.setAttribute("stroke", "#111111");
  line.setAttribute("stroke-width", "4");
  const text = document.createElementNS("http://www.w3.org/2000/svg", "text");
  text.setAttribute("fill", "#ffffff");
  text.setAttribute("stroke", "#111111");
  text.setAttribute("stroke-width", "4");
  text.setAttribute("paint-order", "stroke");
  text.setAttribute("text-anchor", "middle");
  text.setAttribute("font-size", "12");
  text.setAttribute("font-weight", "700");
  svg.append(line, text);
  elements.viewer.append(svg);
  state.measure = svg;
  return line;
}

function clearMeasurement() {
  if (state.measure) state.measure.remove();
  state.measure = null;
}

function imageToViewer(imageX, imageY) {
  return {
    x: state.offsetX + imageX * state.zoom,
    y: state.offsetY + imageY * state.zoom,
  };
}

async function loadSample(layer, imageX = null, imageY = null) {
  if (layer.sample_tiles && Number.isFinite(imageX) && Number.isFinite(imageY)) {
    return loadSampleTile(layer, imageX, imageY);
  }

  const sampleFile = layer.browser_sample_file || layer.sample_file;
  if (!sampleFile && !layer.sample_tiles) return;
  const crop = sampleCropFor(layer, imageX, imageY);
  const existing = state.samples.get(layer.name);
  if (existing && sampleContains(existing, imageX, imageY)) return;
  const key = `${layer.name}\n${crop.left},${crop.top},${crop.width},${crop.height}`;
  if (state.sampleLoads.has(key)) return state.sampleLoads.get(key);
  const generation = state.sampleGeneration;
  const load = (async () => {
    const decoded = await enqueueBitmapLoad(async () => {
      const entry = state.layers.get(layer.name);
      if (!entry || !shouldLoadSample(entry)) return null;
      const blob = crop.tile
        ? await fetchBlob(sampleRegionUrl(layer, crop))
        : await loadSourceBlob(assetUrl(sampleFile));
      return decodeSampleBitmap(blob, crop);
    }, null, SAMPLE_LOAD_PRIORITY);
    if (!decoded) return;
    if (generation !== state.sampleGeneration) {
      if (typeof decoded.bitmap.close === "function") decoded.bitmap.close();
      return;
    }
    const entry = state.layers.get(layer.name);
    if (!entry || !shouldLoadSample(entry)) {
      if (typeof decoded.bitmap.close === "function") decoded.bitmap.close();
      return;
    }
    const canvas = document.createElement("canvas");
    canvas.width = decoded.width;
    canvas.height = decoded.height;
    const ctx = canvas.getContext("2d", { willReadFrequently: true });
    ctx.drawImage(decoded.bitmap, decoded.sourceX, decoded.sourceY, decoded.width, decoded.height, 0, 0, decoded.width, decoded.height);
    if (typeof decoded.bitmap.close === "function") decoded.bitmap.close();
    releaseSample(layer.name);
    state.samples.set(layer.name, {
      canvas,
      ctx,
      width: canvas.width,
      height: canvas.height,
      originX: crop.left,
      originY: crop.top,
      encoding: sampleEncodingFor(layer),
    });
    if (state.lastStatusPoint) requestAnimationFrame(() => refreshStatus());
  })().finally(() => state.sampleLoads.delete(key));
  state.sampleLoads.set(key, load);
  return load;
}

async function loadSampleTile(layer, imageX, imageY) {
  const tile = sampleTileFor(layer, imageX, imageY);
  if (!tile) return;
  const key = sampleTileCacheKey(layer, tile.tileX, tile.tileY);
  if (state.sampleTiles.has(key)) return;
  if (state.sampleTileLoads.has(key)) return state.sampleTileLoads.get(key);
  const generation = state.sampleGeneration;

  const load = (async () => {
    const decoded = await enqueueBitmapLoad(async () => {
      const entry = state.layers.get(layer.name);
      if (!entry || !shouldLoadSample(entry)) return null;
      const blob = await fetchBlob(sampleRegionUrl(layer, tile));
      const bitmap = await createImageBitmap(blob);
      return { bitmap, width: bitmap.width, height: bitmap.height };
    }, null, SAMPLE_LOAD_PRIORITY);

    if (!decoded) return;
    if (generation !== state.sampleGeneration) {
      if (typeof decoded.bitmap.close === "function") decoded.bitmap.close();
      return;
    }
    const entry = state.layers.get(layer.name);
    if (!entry || !shouldLoadSample(entry)) {
      if (typeof decoded.bitmap.close === "function") decoded.bitmap.close();
      return;
    }

    const canvas = document.createElement("canvas");
    canvas.width = decoded.width;
    canvas.height = decoded.height;
    const ctx = canvas.getContext("2d", { willReadFrequently: true });
    ctx.drawImage(decoded.bitmap, 0, 0);
    if (typeof decoded.bitmap.close === "function") decoded.bitmap.close();

    state.sampleTiles.set(key, {
      key,
      layerName: layer.name,
      canvas,
      ctx,
      width: canvas.width,
      height: canvas.height,
      originX: tile.left,
      originY: tile.top,
      tileX: tile.tileX,
      tileY: tile.tileY,
      encoding: sampleEncodingFor(layer),
      lastUsed: performance.now(),
    });
    pruneSampleTileCache();
    if (state.lastStatusPoint) requestAnimationFrame(() => refreshStatus());
  })().finally(() => state.sampleTileLoads.delete(key));

  state.sampleTileLoads.set(key, load);
  return load;
}

async function decodeSampleBitmap(blob, crop) {
  if (crop.full || crop.tile) {
    const bitmap = await createImageBitmap(blob);
    return { bitmap, sourceX: 0, sourceY: 0, width: bitmap.width, height: bitmap.height };
  }
  try {
    const bitmap = await createImageBitmap(blob, crop.left, crop.top, crop.width, crop.height);
    return { bitmap, sourceX: 0, sourceY: 0, width: bitmap.width, height: bitmap.height };
  } catch {
    const bitmap = await createImageBitmap(blob);
    return { bitmap, sourceX: crop.left, sourceY: crop.top, width: crop.width, height: crop.height };
  }
}

function sampleCropFor(layer, imageX, imageY) {
  if (layer.sample_tiles && Number.isFinite(imageX) && Number.isFinite(imageY)) {
    const tile = sampleTileFor(layer, imageX, imageY);
    if (tile) return { tile: true, ...tile };
  }
  if (layer.name === "height" || !Number.isFinite(imageX) || !Number.isFinite(imageY)) {
    return { full: true, left: 0, top: 0, width: state.imageWidth, height: state.imageHeight };
  }
  const centreX = Math.max(0, Math.min(state.imageWidth - 1, Math.floor(imageX)));
  const centreY = Math.max(0, Math.min(state.imageHeight - 1, Math.floor(imageY)));
  const half = Math.floor(SAMPLE_CROP_SIZE / 2);
  const left = Math.max(0, Math.min(Math.max(0, state.imageWidth - SAMPLE_CROP_SIZE), centreX - half));
  const top = Math.max(0, Math.min(Math.max(0, state.imageHeight - SAMPLE_CROP_SIZE), centreY - half));
  return {
    full: false,
    left,
    top,
    width: Math.min(SAMPLE_CROP_SIZE, state.imageWidth - left),
    height: Math.min(SAMPLE_CROP_SIZE, state.imageHeight - top),
  };
}

function sampleTileFor(layer, imageX, imageY) {
  if (!layer.sample_tiles || !Number.isFinite(imageX) || !Number.isFinite(imageY)) return null;
  const tileSize = Number(layer.sample_tiles.size) || DEFAULT_TILE_SIZE;
  const centreX = Math.max(0, Math.min(state.imageWidth - 1, Math.floor(imageX)));
  const centreY = Math.max(0, Math.min(state.imageHeight - 1, Math.floor(imageY)));
  const tileX = Math.floor(centreX / tileSize);
  const tileY = Math.floor(centreY / tileSize);
  const left = tileX * tileSize;
  const top = tileY * tileSize;
  return {
    left,
    top,
    width: Math.min(tileSize, state.imageWidth - left),
    height: Math.min(tileSize, state.imageHeight - top),
    tileX,
    tileY,
  };
}

function sampleTileCacheKey(layer, tileX, tileY) {
  return `${layer.name}\n${tileX},${tileY}`;
}

function sampleRegionUrl(layer, crop) {
  return assetUrl(
    String(layer.sample_tiles.template).replace("{x}", String(crop.tileX)).replace("{y}", String(crop.tileY))
  );
}

function sampleContains(sample, imageX, imageY) {
  if (!Number.isFinite(imageX) || !Number.isFinite(imageY)) return true;
  const x = Math.floor(imageX);
  const y = Math.floor(imageY);
  return x >= sample.originX && y >= sample.originY && x < sample.originX + sample.width && y < sample.originY + sample.height;
}

function releaseSample(layerName) {
  const sample = state.samples.get(layerName);
  if (sample) {
    sample.canvas.width = 0;
    sample.canvas.height = 0;
    state.samples.delete(layerName);
  }
  for (const [key, tile] of state.sampleTiles) {
    if (tile.layerName !== layerName) continue;
    tile.canvas.width = 0;
    tile.canvas.height = 0;
    state.sampleTiles.delete(key);
  }
}

function samplePixel(layerName, imageX, imageY) {
  const rgba = samplePixelRgba(layerName, imageX, imageY);
  if (!rgba) return undefined;
  const entry = state.layers.get(layerName);
  const encoding = sampleEncodingFor(entry?.layer);
  if (layerName !== "height" && !isHeightEncoding(encoding)) return rgba[0];
  const encoded = rgba[0] + rgba[1] * 256;
  return encoded === 0 ? null : encoded - 32768;
}

function samplePixelRgba(layerName, imageX, imageY) {
  const entry = state.layers.get(layerName);
  if (!entry || !shouldLoadSample(entry)) return undefined;
  if (entry?.layer?.kind === "weather-live") {
    const live = state.liveWeather[entry.layer.live_weather_metric];
    if (!live || !Number.isFinite(imageX) || !Number.isFinite(imageY)) return undefined;
    const x = Math.max(0, Math.min(state.imageWidth - 1, Math.floor(imageX)));
    const y = Math.max(0, Math.min(state.imageHeight - 1, Math.floor(imageY)));
    const column = Math.max(0, Math.min(live.columns - 1, Math.floor(x * live.columns / Math.max(1, state.imageWidth))));
    const row = Math.max(0, Math.min(live.rows - 1, Math.floor(y * live.rows / Math.max(1, state.imageHeight))));
    const value = live.values[row * live.columns + column];
    return [value, 0, 0, 255];
  }
  if (entry?.layer?.sample_tiles) {
    const tileInfo = sampleTileFor(entry.layer, imageX, imageY);
    if (!tileInfo) return undefined;
    const key = sampleTileCacheKey(entry.layer, tileInfo.tileX, tileInfo.tileY);
    const tile = state.sampleTiles.get(key);
    if (!tile) {
      loadSample(entry.layer, imageX, imageY).catch(() => undefined);
      return undefined;
    }
    tile.lastUsed = performance.now();
    const x = Math.max(0, Math.min(tile.width - 1, Math.floor(imageX) - tile.originX));
    const y = Math.max(0, Math.min(tile.height - 1, Math.floor(imageY) - tile.originY));
    return tile.ctx.getImageData(x, y, 1, 1).data;
  }

  const sample = state.samples.get(layerName);
  if (!sample || !sampleContains(sample, imageX, imageY)) {
    loadSample(entry.layer, imageX, imageY).catch(() => undefined);
    return undefined;
  }
  const x = Math.max(0, Math.min(sample.width - 1, Math.floor(imageX) - sample.originX));
  const y = Math.max(0, Math.min(sample.height - 1, Math.floor(imageY) - sample.originY));
  return sample.ctx.getImageData(x, y, 1, 1).data;
}

function sampleEncodingFor(layer) {
  if (!layer) return "";
  return String(
    layer.sample_tiles?.encoding ||
    layer.browser_sample_encoding ||
    layer.sample_encoding ||
    ""
  ).toLowerCase();
}

function isHeightEncoding(encoding) {
  return String(encoding || "").includes("signed-decimetres") || String(encoding || "").includes("height");
}

function pruneSampleTileCache() {
  if (state.sampleTiles.size <= MAX_SAMPLE_TILES) return;
  const candidates = Array.from(state.sampleTiles.entries())
    .sort((a, b) => (Number(a[1].lastUsed) || 0) - (Number(b[1].lastUsed) || 0));

  for (const [key, tile] of candidates) {
    if (state.sampleTiles.size <= MAX_SAMPLE_TILES) break;
    tile.canvas.width = 0;
    tile.canvas.height = 0;
    state.sampleTiles.delete(key);
  }
}

function shouldLoadSample(entry) {
  return Boolean(entry?.enabled || (hasEnabledAnimalLayer() && isAnimalSourceLayer(entry?.layer)));
}

async function copyCoordinates(event) {
  const sample = sampleFromEvent(event);
  if (!sample) return;
  const minecraftY = minecraftHeightForCopy(sample);
  const text = `${sample.minecraftX} ${minecraftY} ${sample.minecraftZ}`;
  try {
    await navigator.clipboard.writeText(text);
    setStatus(`Copied Minecraft coordinates: ${text}`);
  } catch {
    setStatus(`Minecraft coordinates: ${text}`);
  }
}

function minecraftHeightForCopy(sample) {
  if (Number.isFinite(sample.minecraftHeight)) return sample.minecraftHeight;

  const displayedHeight = Number(minecraftHeightText(sample));
  if (Number.isFinite(displayedHeight)) return displayedHeight;

  const model = minecraftHeightModel();
  return Number.isFinite(model.seaLevelY) ? model.seaLevelY : 62;
}

function setStatus(message) {
  elements.status.value = message;
  elements.status.textContent = message;
}
