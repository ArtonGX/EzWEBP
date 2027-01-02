(() => {
  "use strict";

  const state = {
    app: null,
    activeNav: "converter", // "converter" | "library"
    viewMode: "source", // "source" | "output"
    keepAspect: true,
    fitMode: "contain",
    effort: 4,
    targetUnit: "MB",
    outputFormat: "webp",
    prevLosslessBeforeGif: false,
    busyDownload: false,
    busyConvert: false,
    activeConvertJobId: null,
    lastSourceId: null,
    selectedFrameIndex: 0,
    hasConverted: false,
    settingsDirty: false,
    customNameDirty: false,
    savedOutputInfo: null,
    saveStatusStale: false,
    sourceAddedToLib: false,
    shiftDown: false,
    toastTimer: null,
    toastActionFn: null,
    popoutQueue: [],
    activePopout: null,
    dragDepth: 0,

    // Library state
    libFolder: "__all__", // "__all__" | "__favorites__" | "" | "<folder>"
    libSearch: "",
    libSort: "newest",
    libData: null,
    lightboxItem: null,
    pendingDeleteFolder: null,
    renamingFolder: null,
    renamingItemPath: null,
    draggingItemPath: null,
    libSelectMode: false,
    libSelected: new Set(),
    bulkDeleteArmed: false,
    bulkDeleteTimer: null,
    themeHoldTimer: null,
    themeHoldTriggered: false,
    searchDebounce: null,

    // Crop editor state
    cropMode: false,
    cropRatio: null,
    crop: null, // { x, y, w, h } in source pixel coordinates
    cropDrag: null,
    cropOverlayRect: null,

    // Trim editor state
    trimMeta: null,
    trimStart: 0,
    trimEnd: 0,
    trimPlaying: false,
    trimPlayTimer: null,
    trimPlayIdx: 0,

    // Tutorial state
    tutorialStep: 0,
    tutorialAutoShown: false,
    tourSteps: [],
    tourReturnNav: null,
    tourRepositionTimer: null,

    // Updater state
    updateInfo: null,
    updateCheckedSilent: false,
    updateBusy: false,
    pendingUpdateModal: false,

    // Discord upload limit state
    activeDiscordTier: "none",
    startupSelectedTier: "free",
    pendingPostTierStartup: false,

    // Emote Maker state (Windows 7TV Studio)
    emote: {
      loaded: false,
      data: null,
      viewTab: "preview", // "preview" | "result"
      width: 128,
      height: 128,
      fitMode: "stretch", // "stretch" | "contain" | "cover"
      format: "webp", // "webp" | "gif"
      quality: 85,
      enforce7tv: true,
      checker: true,
      busy: false,
      libItems: [],
      customNameDirty: false,
      cropMode: false,
      cropRatio: null,
      crop: null,
      cropDrag: null,
      cropOverlayRect: null,
      trimStart: 0,
      trimEnd: 0,
      trimEligible: false,
      dirty: false,
      prefsHydrated: false,
      savedEmoteInfo: null,
      panX: 0.5,
      panY: 0.5,
      panDrag: null,
    },
  };

  const DISCORD_TIERS = {
    none: { key: "none", label: "No limit", limitLabel: "Off", targetKb: null },
    free: { key: "free", label: "Non-Nitro", limitLabel: "20 MB", targetKb: 19456 },
    nitro_basic: { key: "nitro_basic", label: "Nitro Basic", limitLabel: "50 MB", targetKb: 48640 },
    nitro: { key: "nitro", label: "Full Nitro", limitLabel: "1 GB", targetKb: 972800 },
  };

  const PRESETS = {
    crisp: { maxWidth: null, quality: 85, fps: "", effort: 4 },
    balanced: { maxWidth: null, quality: 75, fps: "15", effort: 4 },
    small: { maxWidth: 480, quality: 65, fps: "12", effort: 6 },
    tiny: { maxWidth: 360, quality: 50, fps: "10", effort: 6 },
  };

  const $ = (id) => document.getElementById(id);

  function hasBridge() {
    return Boolean(window.pywebview && window.pywebview.api);
  }

  function encodeRelPath(relPath) {
    return String(relPath || "")
      .split("/")
      .map((seg) => encodeURIComponent(seg))
      .join("/");
  }

  function formatBytes(bytes) {
    if (bytes == null || isNaN(bytes)) return "—";
    if (bytes < 1024) return `${bytes} B`;
    if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(bytes < 10240 ? 1 : 0)} KB`;
    return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
  }

  function formatStats(info) {
    if (!info) return "—";
    const parts = [`${info.width}×${info.height}`];
    if (info.fps) parts.push(`${Number(info.fps).toFixed(info.fps % 1 === 0 ? 0 : 1)} fps`);
    if (info.duration) parts.push(`${Number(info.duration).toFixed(1)}s`);
    parts.push(formatBytes(info.file_size));
    return parts.join(" · ");
  }

  function showToast(message, actionLabel = null, actionFn = null) {
    const toast = $("toast");
    const text = $("toastText");
    const btn = $("toastActionBtn");
    text.textContent = message;
    state.toastActionFn = actionFn;
    if (actionLabel && actionFn) {
      btn.textContent = actionLabel;
      btn.classList.remove("hidden");
    } else {
      btn.classList.add("hidden");
    }
    toast.classList.remove("hidden");
    clearTimeout(state.toastTimer);
    state.toastTimer = setTimeout(() => {
      toast.classList.add("hidden");
    }, actionLabel ? 5200 : 3000);
  }

  function showNextSubtlePopout() {
    if (state.activePopout || !state.popoutQueue.length) return;
    const next = state.popoutQueue.shift();
    state.activePopout = next;
    $("subtlePopoutTitle").textContent = next.title;
    $("subtlePopoutBody").textContent = next.body;
    $("subtlePopoutPrimaryBtn").textContent = next.primaryLabel;
    $("subtlePopoutSecondaryBtn").textContent = next.secondaryLabel;
    $("subtlePopout").classList.remove("hidden");
  }

  function dismissSubtlePopout(runDismiss = false) {
    const cur = state.activePopout;
    state.activePopout = null;
    $("subtlePopout").classList.add("hidden");
    if (runDismiss && cur?.onDismiss) {
      Promise.resolve(cur.onDismiss()).catch(() => {});
    }
    if (state.popoutQueue.length) {
      setTimeout(() => showNextSubtlePopout(), 160);
    }
  }

  function maybeQueueFirstConvertPopouts(updated) {
    if (updated?.output?.output_format !== "webp" || updated.editing_library_item) return;
    const settings = updated.settings || {};
    if (
      !settings.has_prompted_first_convert_autosave &&
      updated.last_auto_saved?.destination === "library" &&
      !state.popoutQueue.some((p) => p.id === "autosave") &&
      state.activePopout?.id !== "autosave"
    ) {
      state.popoutQueue.push({
        id: "autosave",
        title: "Auto-saved to Library",
        body: "Converted WebPs save to your Library automatically. Keep it on?",
        primaryLabel: "Keep on",
        secondaryLabel: "Turn off",
        onPrimary: async () => {
          await patchSettings({ has_prompted_first_convert_autosave: true });
        },
        onSecondary: async () => {
          await patchSettings({
            auto_save_on_convert: false,
            has_prompted_first_convert_autosave: true,
          });
          showToast("Auto-save turned off — change anytime in Settings");
        },
        onDismiss: async () => {
          await patchSettings({ has_prompted_first_convert_autosave: true });
        },
      });
    }
    if (
      !settings.has_prompted_first_convert_autocopy &&
      !settings.auto_copy_on_convert &&
      !state.popoutQueue.some((p) => p.id === "autocopy") &&
      state.activePopout?.id !== "autocopy"
    ) {
      state.popoutQueue.push({
        id: "autocopy",
        title: "Auto-copy converted WebPs?",
        body: "Automatically copy each WebP to your clipboard right after converting?",
        primaryLabel: "Yes, turn on",
        secondaryLabel: "No thanks",
        onPrimary: async () => {
          await patchSettings({
            auto_copy_on_convert: true,
            has_prompted_first_convert_autocopy: true,
          });
          try {
            await apiFetch("/api/output/copy", { method: "POST" });
            showToast("Auto-copy enabled & copied");
          } catch (_) {
            showToast("Auto-copy enabled");
          }
        },
        onSecondary: async () => {
          await patchSettings({ has_prompted_first_convert_autocopy: true });
        },
        onDismiss: async () => {
          await patchSettings({ has_prompted_first_convert_autocopy: true });
        },
      });
    }
    showNextSubtlePopout();
  }

  async function apiFetch(url, options = {}) {
    const resp = await fetch(url, options);
    const data = await resp.json().catch(() => ({}));
    if (!resp.ok) {
      throw new Error(data.error || `Request failed (${resp.status})`);
    }
    return data;
  }

  async function pollJob(jobId, onProgress) {
    while (true) {
      const job = await apiFetch(`/api/job/${jobId}`);
      if (onProgress) onProgress(job.progress || 0, job.message || "");
      if (job.status === "done") return job.result;
      if (job.status === "cancelled") {
        const cancelErr = new Error("Conversion cancelled");
        cancelErr.cancelled = true;
        throw cancelErr;
      }
      if (job.status === "error") throw new Error(job.error || "Operation failed.");
      await new Promise((r) => setTimeout(r, 180));
    }
  }

  function setWindowMaximized(maximized) {
    const isMax = Boolean(maximized);
    document.body.classList.toggle("window-maximized", isMax);
    const maxBtn = $("winMaxBtn");
    if (maxBtn) {
      const label = isMax ? "Restore" : "Maximize";
      maxBtn.title = label;
      maxBtn.setAttribute("aria-label", label);
    }
  }
  window.__ezwebpSetMaximized = setWindowMaximized;

  async function enableDesktopChrome() {
    document.body.classList.add("desktop-mode");
    if (hasBridge() && typeof window.pywebview.api.window_is_maximized === "function") {
      try {
        const isMax = await window.pywebview.api.window_is_maximized();
        setWindowMaximized(isMax);
      } catch (_err) {
        // Ignore if bridge isn't fully ready yet
      }
    }
  }

  function applyTheme(theme) {
    const valid = theme === "light" || theme === "oled" ? theme : "dark";
    document.documentElement.setAttribute("data-theme", valid);
    if (hasBridge() && typeof window.pywebview.api.set_window_theme === "function") {
      try {
        window.pywebview.api.set_window_theme(valid);
      } catch (_err) {
        // Non-fatal
      }
    }
  }

  function triggerThemeEclipse(nextTheme, anchorEl) {
    const ripple = $("themeRipple");
    const rect = anchorEl ? anchorEl.getBoundingClientRect() : null;
    const rx = rect ? `${rect.left + rect.width / 2}px` : "92vw";
    const ry = rect ? `${rect.top + rect.height / 2}px` : "24px";
    ripple.style.setProperty("--rx", rx);
    ripple.style.setProperty("--ry", ry);
    ripple.style.setProperty("--ripple-color", nextTheme === "oled" ? "#000000" : "#161619");
    ripple.classList.remove("hidden", "animate");
    void ripple.offsetWidth;
    ripple.classList.add("animate");
    setTimeout(() => {
      applyTheme(nextTheme);
      patchSettings({ theme: nextTheme });
    }, 180);
    setTimeout(() => {
      ripple.classList.remove("animate");
      ripple.classList.add("hidden");
    }, 660);
    showToast(nextTheme === "oled" ? "Pure Black OLED mode" : "Dark mode");
  }

  function setActivePill(container, matchFn) {
    container.querySelectorAll(".pill").forEach((btn) => {
      btn.classList.toggle("active", Boolean(matchFn(btn)));
    });
  }

  function setActiveSeg(container, matchFn) {
    container.querySelectorAll(".seg-btn").forEach((btn) => {
      btn.classList.toggle("active", Boolean(matchFn(btn)));
    });
  }

  function switchNav(nav) {
    state.activeNav = nav === "library" ? "library" : (nav === "emote" ? "emote" : "converter");
    const isLib = state.activeNav === "library";
    const isEmote = state.activeNav === "emote";
    const isConv = state.activeNav === "converter";

    $("navConverterBtn").classList.toggle("active", isConv);
    $("navConverterBtn").setAttribute("aria-selected", String(isConv));
    $("navLibraryBtn").classList.toggle("active", isLib);
    $("navLibraryBtn").setAttribute("aria-selected", String(isLib));
    $("navEmoteBtn").classList.toggle("active", isEmote);
    $("navEmoteBtn").setAttribute("aria-selected", String(isEmote));

    if (isLib) {
      if (state.cropMode) setCropMode(false);
      $("landingView").classList.add("hidden");
      $("editorView").classList.add("hidden");
      $("headerUrlForm").classList.add("hidden");
      $("emoteView").classList.add("hidden");
      $("libraryView").classList.remove("hidden");
      loadLibrary();
    } else if (isEmote) {
      if (state.cropMode) setCropMode(false);
      $("landingView").classList.add("hidden");
      $("editorView").classList.add("hidden");
      $("headerUrlForm").classList.add("hidden");
      $("libraryView").classList.add("hidden");
      $("emoteView").classList.remove("hidden");
      if (!state.emote.loaded) {
        loadEmoteState();
      } else {
        renderEmoteView();
      }
    } else {
      $("libraryView").classList.add("hidden");
      $("emoteView").classList.add("hidden");
      const hasSource = Boolean(state.app?.source);
      $("landingView").classList.toggle("hidden", hasSource);
      $("editorView").classList.toggle("hidden", !hasSource);
      $("headerUrlForm").classList.toggle("hidden", !hasSource);
    }
  }

  function populateFolderSelect(selectEl, folders, selectedValue) {
    const current = selectedValue != null ? selectedValue : selectEl.value;
    selectEl.innerHTML = "";
    const unsorted = document.createElement("option");
    unsorted.value = "";
    unsorted.textContent = "Unsorted";
    selectEl.appendChild(unsorted);
    (folders || []).forEach((name) => {
      const opt = document.createElement("option");
      opt.value = name;
      opt.textContent = name;
      selectEl.appendChild(opt);
    });
    const exists = Array.from(selectEl.options).some((o) => o.value === current);
    selectEl.value = exists ? current : "";
  }

  function isFullCrop(crop, src) {
    if (!crop || !src) return true;
    return (
      crop.x <= 0 &&
      crop.y <= 0 &&
      crop.w >= src.width &&
      crop.h >= src.height
    );
  }

  function getActiveCrop() {
    const src = state.app?.source;
    if (!src || !state.crop || isFullCrop(state.crop, src)) return null;
    return state.crop;
  }

  function getEffectiveSourceDims() {
    const src = state.app?.source;
    if (!src) return null;
    const crop = getActiveCrop();
    if (crop) return { width: crop.w, height: crop.h };
    return { width: src.width, height: src.height };
  }

  function normalizeCropRect(rect, src) {
    const minW = Math.min(16, src.width);
    const minH = Math.min(16, src.height);
    let w = Math.max(minW, Math.min(src.width, Math.round(rect.w)));
    let h = Math.max(minH, Math.min(src.height, Math.round(rect.h)));
    let x = Math.max(0, Math.min(src.width - w, Math.round(rect.x)));
    let y = Math.max(0, Math.min(src.height - h, Math.round(rect.y)));
    return { x, y, w, h };
  }

  function updateCropIndicator() {
    const btn = $("cropBtn");
    const hasCrop = Boolean(getActiveCrop());
    btn.classList.toggle("has-crop", hasCrop);
    btn.classList.toggle("active", state.cropMode);
    btn.setAttribute("aria-pressed", String(state.cropMode));
    btn.title = hasCrop
      ? `Crop frame (${state.crop.w}×${state.crop.h})`
      : "Crop frame";
  }

  function updateEffectiveDimUI() {
    const dims = getEffectiveSourceDims();
    if (!dims) return;
    $("widthInput").placeholder = String(dims.width);
    $("heightInput").placeholder = String(dims.height);
    updateScaleMeta();
    const src = state.app?.source;
    if (src) {
      $("sourceStats").textContent = formatSourceStats(src);
    }
  }

  function formatSourceStats(info) {
    if (!info) return "—";
    const crop = getActiveCrop();
    const dimLabel = crop
      ? `${info.width}×${info.height} → ${crop.w}×${crop.h}`
      : `${info.width}×${info.height}`;
    const parts = [dimLabel];
    if (info.fps) parts.push(`${Number(info.fps).toFixed(info.fps % 1 === 0 ? 0 : 1)} fps`);
    if (info.duration) parts.push(`${Number(info.duration).toFixed(1)}s`);
    parts.push(formatBytes(info.file_size));
    return parts.join(" · ");
  }

  function syncCropInputs() {
    const src = state.app?.source;
    if (!src) return;
    const c = state.crop || { x: 0, y: 0, w: src.width, h: src.height };
    $("cropXInput").value = String(c.x);
    $("cropYInput").value = String(c.y);
    $("cropWInput").value = String(c.w);
    $("cropHInput").value = String(c.h);
    $("cropXInput").max = String(Math.max(0, src.width - Math.min(16, src.width)));
    $("cropYInput").max = String(Math.max(0, src.height - Math.min(16, src.height)));
    $("cropWInput").max = String(src.width);
    $("cropHInput").max = String(src.height);
  }

  function renderCropBox() {
    const src = state.app?.source;
    const rect = state.cropOverlayRect;
    if (!src || !rect || !state.cropMode) return;
    const c = state.crop || { x: 0, y: 0, w: src.width, h: src.height };
    const box = $("cropBox");
    box.style.left = `${(c.x / src.width) * 100}%`;
    box.style.top = `${(c.y / src.height) * 100}%`;
    box.style.width = `${(c.w / src.width) * 100}%`;
    box.style.height = `${(c.h / src.height) * 100}%`;
    syncCropInputs();
  }

  function syncCropOverlayBounds() {
    const overlay = $("cropOverlay");
    const src = state.app?.source;
    if (!state.cropMode || !src || state.viewMode !== "source" || state.activeNav !== "converter") {
      overlay.classList.add("hidden");
      return;
    }

    const canvas = $("previewCanvas");
    const media = src.kind === "video" ? $("previewVideo") : $("previewImage");
    if (!media || media.classList.contains("hidden")) {
      overlay.classList.add("hidden");
      return;
    }

    const canvasRect = canvas.getBoundingClientRect();
    const mediaRect = media.getBoundingClientRect();
    if (mediaRect.width < 4 || mediaRect.height < 4) {
      overlay.classList.add("hidden");
      return;
    }

    const natW = src.kind === "video" ? (media.videoWidth || src.width) : (media.naturalWidth || src.width);
    const natH = src.kind === "video" ? (media.videoHeight || src.height) : (media.naturalHeight || src.height);
    if (!natW || !natH) {
      overlay.classList.add("hidden");
      return;
    }

    // Compute exact rendered content rectangle inside object-fit: contain box
    const mediaAspect = natW / natH;
    const boxAspect = mediaRect.width / mediaRect.height;
    let drawW = mediaRect.width;
    let drawH = mediaRect.height;
    let offX = 0;
    let offY = 0;
    if (boxAspect > mediaAspect) {
      drawW = mediaRect.height * mediaAspect;
      offX = (mediaRect.width - drawW) / 2;
    } else {
      drawH = mediaRect.width / mediaAspect;
      offY = (mediaRect.height - drawH) / 2;
    }

    const left = mediaRect.left - canvasRect.left + offX;
    const top = mediaRect.top - canvasRect.top + offY;
    overlay.style.left = `${left}px`;
    overlay.style.top = `${top}px`;
    overlay.style.width = `${drawW}px`;
    overlay.style.height = `${drawH}px`;
    overlay.classList.remove("hidden");
    state.cropOverlayRect = { left, top, width: drawW, height: drawH };
    renderCropBox();
  }

  function setCropMode(enabled) {
    const src = state.app?.source;
    const next = Boolean(enabled && src);
    if (next && state.viewMode !== "source") {
      state.viewMode = "source";
      renderApp(state.app);
    }
    state.cropMode = next;
    if (next && src && !state.crop) {
      state.crop = { x: 0, y: 0, w: src.width, h: src.height };
    }
    $("cropBar").classList.toggle("hidden", !next);
    updateCropIndicator();
    if (next) {
      requestAnimationFrame(() => syncCropOverlayBounds());
    } else {
      $("cropOverlay").classList.add("hidden");
      if (getActiveCrop() === null) state.crop = null;
    }
  }

  function applyCropAspectRatio(ratioStr) {
    const src = state.app?.source;
    if (!src) return;
    if (!ratioStr) {
      state.cropRatio = null;
      setActivePill($("cropRatioPills"), (b) => b.dataset.ratio === "");
      return;
    }
    const [rw, rh] = ratioStr.split(":").map(Number);
    if (!rw || !rh) return;
    const ratio = rw / rh;
    state.cropRatio = ratio;
    setActivePill($("cropRatioPills"), (b) => b.dataset.ratio === ratioStr);

    const cur = state.crop || { x: 0, y: 0, w: src.width, h: src.height };
    const cx = cur.x + cur.w / 2;
    const cy = cur.y + cur.h / 2;

    let w = cur.w;
    let h = w / ratio;
    if (h > src.height) {
      h = src.height;
      w = h * ratio;
    }
    if (w > src.width) {
      w = src.width;
      h = w / ratio;
    }
    state.crop = normalizeCropRect({ x: cx - w / 2, y: cy - h / 2, w, h }, src);
    renderCropBox();
    updateCropIndicator();
    updateEffectiveDimUI();
    markDirty(false);
  }

  function resetCrop(clearMode = false) {
    const src = state.app?.source;
    state.cropRatio = null;
    setActivePill($("cropRatioPills"), (b) => b.dataset.ratio === "");
    state.crop = (src && state.cropMode && !clearMode)
      ? { x: 0, y: 0, w: src.width, h: src.height }
      : null;
    if (clearMode) {
      state.cropMode = false;
      $("cropBar").classList.add("hidden");
      $("cropOverlay").classList.add("hidden");
    } else if (state.cropMode) {
      renderCropBox();
    }
    updateCropIndicator();
    updateEffectiveDimUI();
    markDirty(false);
  }

  function updateScaleMeta() {
    const dims = getEffectiveSourceDims();
    if (!dims) {
      $("scaleMeta").textContent = "100%";
      $("scaleRange").value = "100";
      return;
    }
    const w = parseInt($("widthInput").value, 10) || dims.width;
    const h = parseInt($("heightInput").value, 10) || dims.height;
    const pct = Math.round(((w / dims.width) + (h / dims.height)) * 50);
    $("scaleMeta").textContent = `${pct}%`;
    $("scaleRange").value = String(Math.max(10, Math.min(100, pct)));
  }

  function updateFitModeVisibility() {
    const src = state.app?.source;
    const isSeq = src?.kind === "sequence";
    $("fitModeField").classList.toggle("hidden", state.keepAspect && !isSeq);
  }

  function isEditingLibraryItem() {
    return Boolean(state.app?.editing_library_item);
  }

  function updateOutputFormatUI() {
    const isGif = state.outputFormat === "gif";
    setActiveSeg($("outputFormatSeg"), (b) => b.dataset.format === state.outputFormat);
    $("outputExtLabel").textContent = isGif ? ".gif" : ".webp";
    const losslessEl = $("losslessToggle");
    losslessEl.disabled = isGif;
    if (isGif) {
      if (losslessEl.checked) {
        state.prevLosslessBeforeGif = true;
        losslessEl.checked = false;
        $("qualityRange").disabled = false;
        $("qualityMeta").textContent = `Quality ${$("qualityRange").value}`;
      }
    } else if (state.prevLosslessBeforeGif) {
      losslessEl.checked = true;
      state.prevLosslessBeforeGif = false;
      $("qualityRange").disabled = true;
      $("qualityMeta").textContent = "Lossless";
    }
    updateConvertButtonLabel();
  }

  function triggerCopyReadyAnimation() {
    const btn = $("copyOutputBtn");
    if (!btn) return;
    btn.classList.remove("ready-pop");
    void btn.offsetWidth;
    btn.classList.add("ready-pop");
    setTimeout(() => {
      btn.classList.remove("ready-pop");
    }, 900);
  }

  function renderSaveMenu() {
    const out = state.app?.output;
    const editItem = state.app?.editing_library_item || null;
    const hasOut = Boolean(out);

    $("saveActions").classList.toggle("hidden", !hasOut);
    // Avoid duplicate footer row once output exists in Library edit mode
    $("editLibActions").classList.toggle("hidden", !editItem || hasOut);

    if (!hasOut) {
      $("saveStatusBar").classList.add("hidden");
      return;
    }

    const saved = state.savedOutputInfo;
    const statusBar = $("saveStatusBar");
    if (saved) {
      $("saveStatusText").textContent = saved.label;
      statusBar.classList.toggle("stale", Boolean(state.saveStatusStale));
      statusBar.classList.remove("hidden");
      const actBtn = $("saveStatusActionBtn");
      if (saved.actionLabel && saved.actionFn) {
        actBtn.textContent = saved.actionLabel;
        actBtn.classList.remove("hidden");
      } else {
        actBtn.classList.add("hidden");
      }
    } else {
      statusBar.classList.add("hidden");
    }

    const isSaved = Boolean(saved && !state.saveStatusStale);
    const defaultTarget = state.app?.settings?.default_save_target || "library";
    $("saveFolderRow").classList.toggle("hidden", Boolean(editItem));

    if (editItem) {
      $("savePrimaryBtn").classList.add("hidden");
      $("saveAsQuickBtn").classList.add("hidden");
      $("saveCopyPrimaryBtn").classList.remove("hidden");
      $("saveMoreSummary").textContent = "Export or rename";
    } else if (isSaved) {
      $("savePrimaryBtn").classList.add("hidden");
      $("saveCopyPrimaryBtn").classList.add("hidden");
      $("saveAsQuickBtn").classList.remove("hidden");
      $("saveMoreSummary").textContent = "Save another copy or rename";
    } else {
      $("saveAsQuickBtn").classList.add("hidden");
      $("saveCopyPrimaryBtn").classList.add("hidden");
      $("savePrimaryBtn").classList.remove("hidden");
      $("savePrimaryBtn").textContent = defaultTarget === "custom" ? "Quick Save" : "Save to Library";
      $("saveMoreSummary").textContent = "Rename or pick folder";
    }
  }

  function updateConvertButtonLabel() {
    const btn = $("convertBtn");
    if (state.busyConvert) return;
    btn.classList.remove("dirty", "is-done");
    if (isEditingLibraryItem()) {
      if (!state.hasConverted) {
        btn.textContent = "Save Changes";
      } else if (state.settingsDirty) {
        btn.textContent = "Save Changes";
        btn.classList.add("dirty");
      } else {
        btn.textContent = "Saved ✓";
        btn.classList.add("is-done");
      }
      return;
    }
    const fmtLabel = state.outputFormat === "gif" ? "GIF" : "WebP";
    if (!state.hasConverted) {
      btn.textContent = `Convert to ${fmtLabel}`;
    } else if (state.settingsDirty) {
      btn.textContent = `Re-convert to ${fmtLabel}`;
      btn.classList.add("dirty");
    } else {
      btn.textContent = "Converted ✓";
      btn.classList.add("is-done");
    }
  }

  function markDirty(clearPreset = false) {
    if (clearPreset) {
      setActivePill($("presetPills"), () => false);
    }
    if (state.hasConverted && !state.settingsDirty) {
      state.settingsDirty = true;
      state.saveStatusStale = true;
      updateConvertButtonLabel();
      renderSaveMenu();
    }
  }

  function applyPreset(name) {
    const p = PRESETS[name];
    if (!p) return;
    const src = state.app?.source;
    const dims = getEffectiveSourceDims();
    if (p.maxWidth && dims && dims.width > p.maxWidth) {
      $("widthInput").value = String(p.maxWidth);
      if (state.keepAspect) {
        $("heightInput").value = String(Math.max(16, Math.round((p.maxWidth * dims.height) / dims.width)));
      }
      setActivePill($("widthPills"), (b) => b.dataset.width === String(p.maxWidth));
    } else if (p.maxWidth === null) {
      $("widthInput").value = "";
      $("heightInput").value = "";
      setActivePill($("widthPills"), (b) => b.dataset.width === "");
    }
    updateScaleMeta();

    $("qualityRange").value = String(p.quality);
    $("qualityRange").disabled = false;
    $("losslessToggle").checked = false;
    $("qualityMeta").textContent = `Quality ${p.quality}`;

    if (src && src.kind !== "sequence" && src.kind !== "image") {
      $("fpsInput").value = p.fps;
      setActivePill($("fpsPills"), (b) => b.dataset.fps === p.fps);
    }

    state.effort = p.effort;
    setActiveSeg($("effortSeg"), (b) => parseInt(b.dataset.effort, 10) === p.effort);
    setActivePill($("presetPills"), (b) => b.dataset.preset === name);
    markDirty(false);
  }

  function formatTimelineTime(sec, includeTenths = false) {
    const safe = Math.max(0, Number(sec) || 0);
    const totalTenths = Math.round(safe * 10);
    const wholeSec = includeTenths ? Math.floor(totalTenths / 10) : Math.round(safe);
    const tenths = totalTenths % 10;
    const mins = Math.floor(wholeSec / 60);
    const remSec = wholeSec % 60;
    const base = `${mins}:${String(remSec).padStart(2, "0")}`;
    return includeTenths ? `${base}.${tenths}` : base;
  }

  function pickTimelineTickStep(duration) {
    const dur = Math.max(0.5, Number(duration) || 1);
    const steps = [0.5, 1, 2, 5, 10, 15, 30, 60, 120, 300];
    for (const s of steps) {
      if (dur / s <= 8) return s;
    }
    return 600;
  }

  function createTimelineTrimController(cfg) {
    const ctrl = {
      cfg,
      duration: 0,
      start: 0,
      end: 0,
      playhead: 0,
      mode: "none", // "video" | "anim" | "none"
      animPlaying: true,
      animScrubbing: false,
      animFrameDriven: false,
      lastAnimPlaySec: -1,
      animFrameUrl: "",
      animInFlight: false,
      animPendingReq: null, // { sec, exact }
      videoPendingSeek: null, // { sec, exact }
      userPausedVideo: false,
      filmstripToken: 0,
      dragMode: null,
      lastRafTs: 0,
      rafId: 0,
      initialized: false,
    };

    const el = (id) => $(id);

    function isTrimmed() {
      return ctrl.duration > 0 && (ctrl.start > 0.05 || ctrl.end < ctrl.duration - 0.05);
    }

    function isPreviewActive() {
      return cfg.isPreviewActive ? Boolean(cfg.isPreviewActive()) : true;
    }

    function ensureSourceView() {
      if (cfg.onInteract) cfg.onInteract();
    }

    function quantizeAnimSec(sec) {
      return Number(Math.max(ctrl.start, Math.min(ctrl.end, Math.round(sec * 24) / 24)).toFixed(3));
    }

    function setPlayButtonVisual(isPlaying) {
      const btn = el(cfg.playBtnId);
      if (!btn) return;
      const playIcon = btn.querySelector(".icon-play");
      const pauseIcon = btn.querySelector(".icon-pause");
      if (playIcon) playIcon.classList.toggle("hidden", isPlaying);
      if (pauseIcon) pauseIcon.classList.toggle("hidden", !isPlaying);
      btn.setAttribute("aria-pressed", String(Boolean(isPlaying)));
    }

    function flashHandle(which) {
      const bar = el(cfg.barId);
      if (!bar) return;
      const h = bar.querySelector(which === "start" ? ".trim-handle-start" : ".trim-handle-end");
      if (!h) return;
      h.classList.remove("is-flashing");
      void h.offsetWidth;
      h.classList.add("is-flashing");
      setTimeout(() => h.classList.remove("is-flashing"), 360);
    }

    function buildRuler() {
      const ruler = el(cfg.rulerId);
      if (!ruler) return;
      ruler.innerHTML = "";
      const dur = ctrl.duration;
      if (dur <= 0) return;
      const majorStep = pickTimelineTickStep(dur);
      const minorDiv = majorStep <= 1 ? 2 : (majorStep === 2 ? 4 : (majorStep === 5 ? 5 : 4));
      const minorStep = majorStep / minorDiv;

      const totalMinors = Math.floor(dur / minorStep + 1e-6);
      for (let i = 0; i <= totalMinors; i++) {
        const t = i * minorStep;
        if (t > dur + 1e-4) break;
        const pct = Math.max(0, Math.min(100, (t / dur) * 100));
        const isMajor = (i % minorDiv === 0);
        const tick = document.createElement("span");
        tick.className = `trim-tick ${isMajor ? "major" : "minor"}`;
        tick.style.left = `${pct}%`;
        ruler.appendChild(tick);

        if (isMajor && pct <= 93) {
          const lbl = document.createElement("span");
          lbl.className = `trim-tick-label${pct <= 1 ? " is-start" : ""}`;
          lbl.style.left = `${pct}%`;
          lbl.textContent = formatTimelineTime(t, majorStep < 1);
          ruler.appendChild(lbl);
        }
      }

      // Always show final duration label cleanly right-aligned
      const endTick = document.createElement("span");
      endTick.className = "trim-tick major";
      endTick.style.left = "100%";
      ruler.appendChild(endTick);
      const endLbl = document.createElement("span");
      endLbl.className = "trim-tick-label is-end";
      endLbl.style.left = "100%";
      endLbl.textContent = formatTimelineTime(dur, dur < 10);
      ruler.appendChild(endLbl);
    }

    function syncInputsAndBadges() {
      const sInput = el(cfg.startInputId);
      const eInput = el(cfg.endInputId);
      if (sInput) sInput.value = String(Number(ctrl.start.toFixed(2)));
      if (eInput) eInput.value = String(Number(ctrl.end.toFixed(2)));
      const sTip = el(cfg.startTipId);
      const eTip = el(cfg.endTipId);
      if (sTip) sTip.textContent = formatTimelineTime(ctrl.start, true);
      if (eTip) eTip.textContent = formatTimelineTime(ctrl.end, true);
      const clipLenEl = el(cfg.clipLenId);
      if (clipLenEl) {
        const len = Math.max(0.1, ctrl.end - ctrl.start);
        clipLenEl.textContent = `Clip ${len.toFixed(1)}s`;
      }
      updatePlayheadUI();
    }

    function updatePlayheadUI() {
      const dur = Math.max(0.01, ctrl.duration);
      const ph = Math.max(0, Math.min(ctrl.duration, ctrl.playhead));
      const pct = (ph / dur) * 100;
      const playheadEl = el(cfg.playheadId);
      if (playheadEl) playheadEl.style.left = `${pct}%`;
      const readoutEl = el(cfg.readoutId);
      if (readoutEl) {
        readoutEl.textContent = `${formatTimelineTime(ph, true)} / ${formatTimelineTime(ctrl.duration, true)}`;
      }
    }

    function updateVisuals() {
      const dur = Math.max(0.01, ctrl.duration);
      const leftPct = Math.max(0, Math.min(100, (ctrl.start / dur) * 100));
      const rightPct = Math.max(leftPct, Math.min(100, (ctrl.end / dur) * 100));
      const fill = el(cfg.fillId);
      const cutL = el(cfg.cutLeftId);
      const cutR = el(cfg.cutRightId);
      if (fill) {
        fill.style.left = `${leftPct}%`;
        fill.style.width = `${Math.max(0.6, rightPct - leftPct)}%`;
      }
      if (cutL) cutL.style.width = `${leftPct}%`;
      if (cutR) cutR.style.width = `${Math.max(0, 100 - rightPct)}%`;
      syncInputsAndBadges();
    }

    function isVisible() {
      const bar = el(cfg.barId);
      return Boolean(bar && !bar.classList.contains("hidden") && ctrl.duration > 0);
    }

    function flushAnimFrameFetch() {
      if (ctrl.mode !== "anim" || !isPreviewActive() || ctrl.animInFlight || ctrl.animPendingReq === null) return;
      const req = ctrl.animPendingReq;
      ctrl.animPendingReq = null;
      const urlBase = cfg.getAnimFrameUrl ? cfg.getAnimFrameUrl(req.sec, req.exact) : "";
      if (!urlBase) return;
      ctrl.animInFlight = true;
      const probe = new Image();
      probe.onload = () => {
        ctrl.animInFlight = false;
        if (ctrl.mode === "anim" && (ctrl.animScrubbing || ctrl.animFrameDriven) && isPreviewActive()) {
          ctrl.animFrameUrl = urlBase;
          const img = el(cfg.imageId);
          if (img) {
            img.src = urlBase;
            img.setAttribute("data-src", urlBase);
          }
        }
        if (ctrl.animPendingReq !== null) flushAnimFrameFetch();
      };
      probe.onerror = () => {
        ctrl.animInFlight = false;
        if (ctrl.animPendingReq !== null) flushAnimFrameFetch();
      };
      probe.src = urlBase;
    }

    function applyVideoSeek(sec, exact) {
      const video = el(cfg.videoId);
      if (!video || !isFinite(video.duration)) return;
      const clamped = Math.max(0, Math.min(video.duration, sec));
      if (video.seeking && !exact) {
        ctrl.videoPendingSeek = { sec: clamped, exact: false };
        return;
      }
      if (!exact && typeof video.fastSeek === "function") {
        try {
          video.fastSeek(clamped);
          return;
        } catch (_) {}
      }
      ctrl.videoPendingSeek = null;
      video.currentTime = clamped;
    }

    function scrubPreviewTo(sec, exact = true) {
      ensureSourceView();
      const clamped = Math.max(0, Math.min(ctrl.duration, sec));
      ctrl.playhead = clamped;
      updatePlayheadUI();
      if (ctrl.mode === "video") {
        applyVideoSeek(clamped, exact);
      } else if (ctrl.mode === "anim") {
        ctrl.animPlaying = false;
        ctrl.animScrubbing = true;
        ctrl.animFrameDriven = true;
        ctrl.lastAnimPlaySec = -1;
        setPlayButtonVisual(false);
        ctrl.animPendingReq = { sec: clamped, exact };
        flushAnimFrameFetch();
      }
    }

    function resumeAnimPlayback() {
      if (ctrl.mode !== "anim") return;
      ensureSourceView();
      ctrl.animPlaying = true;
      ctrl.animScrubbing = false;
      ctrl.animFrameDriven = true;
      ctrl.lastRafTs = performance.now();
      if (ctrl.playhead < ctrl.start || ctrl.playhead >= ctrl.end - 0.05) {
        ctrl.playhead = ctrl.start;
      }
      const qSec = quantizeAnimSec(ctrl.playhead);
      ctrl.lastAnimPlaySec = qSec;
      ctrl.animPendingReq = { sec: qSec, exact: false };
      setPlayButtonVisual(true);
      flushAnimFrameFetch();
      ensureRaf();
    }

    function togglePlay() {
      if (!isVisible()) return;
      const wasInactive = !isPreviewActive();
      ensureSourceView();
      if (ctrl.mode === "video") {
        const video = el(cfg.videoId);
        if (!video) return;
        if (video.paused || wasInactive) {
          ctrl.userPausedVideo = false;
          if (video.currentTime < ctrl.start - 0.05 || video.currentTime >= ctrl.end - 0.05) {
            video.currentTime = ctrl.start;
          }
          video.play().catch(() => {});
          setPlayButtonVisual(true);
          ensureRaf();
        } else {
          ctrl.userPausedVideo = true;
          video.pause();
          setPlayButtonVisual(false);
        }
      } else if (ctrl.mode === "anim") {
        if (ctrl.animPlaying && !wasInactive) {
          ctrl.animPlaying = false;
          ctrl.animScrubbing = true;
          ctrl.animFrameDriven = true;
          ctrl.lastAnimPlaySec = -1;
          setPlayButtonVisual(false);
          ctrl.animPendingReq = { sec: ctrl.playhead, exact: true };
          flushAnimFrameFetch();
        } else {
          resumeAnimPlayback();
        }
      }
    }

    function getCurrentTime() {
      if (ctrl.mode === "video") {
        const video = el(cfg.videoId);
        if (video && isFinite(video.duration)) {
          return Math.max(0, Math.min(ctrl.duration, video.currentTime || 0));
        }
      }
      return Math.max(0, Math.min(ctrl.duration, ctrl.playhead || 0));
    }

    function setRange(start, end, emitChange = true) {
      const dur = Math.max(0.1, ctrl.duration);
      let s = Math.max(0, Math.min(dur - 0.1, Number(start) || 0));
      let e = Math.max(s + 0.1, Math.min(dur, Number(end) || dur));
      ctrl.start = Number(s.toFixed(2));
      ctrl.end = Number(e.toFixed(2));
      updateVisuals();
      if (ctrl.mode === "anim" && isTrimmed()) {
        ctrl.animFrameDriven = true;
        ctrl.lastAnimPlaySec = -1;
        if (ctrl.animPlaying && !ctrl.dragMode) {
          if (ctrl.playhead < ctrl.start || ctrl.playhead >= ctrl.end) {
            ctrl.playhead = ctrl.start;
            updatePlayheadUI();
          }
          if (isPreviewActive()) {
            const qSec = quantizeAnimSec(ctrl.playhead);
            ctrl.lastAnimPlaySec = qSec;
            ctrl.animPendingReq = { sec: qSec, exact: false };
            flushAnimFrameFetch();
            ensureRaf();
          }
        }
      } else if (ctrl.mode === "video" && !ctrl.dragMode && isTrimmed() && isPreviewActive()) {
        const video = el(cfg.videoId);
        if (video && !video.paused && isFinite(video.duration)) {
          if (video.currentTime < ctrl.start - 0.05 || video.currentTime >= ctrl.end - 0.02) {
            video.currentTime = ctrl.start;
          }
        }
      }
      if (emitChange && cfg.onChange) cfg.onChange(ctrl.start, ctrl.end);
    }

    function markStart() {
      if (!isVisible()) return;
      ensureSourceView();
      const t = getCurrentTime();
      const dur = Math.max(0.1, ctrl.duration);
      const s = Math.max(0, Math.min(dur - 0.1, Number(t.toFixed(2))));
      let e = ctrl.end;
      if (s >= e - 0.1) e = dur;
      setRange(s, e, true);
      flashHandle("start");
    }

    function markEnd() {
      if (!isVisible()) return;
      ensureSourceView();
      const t = getCurrentTime();
      const dur = Math.max(0.1, ctrl.duration);
      const e = Math.max(0.1, Math.min(dur, Number(t.toFixed(2))));
      let s = ctrl.start;
      if (e <= s + 0.1) s = 0;
      setRange(s, e, true);
      flashHandle("end");
    }

    function resetTrim() {
      if (!isVisible()) return;
      ensureSourceView();
      setRange(0, ctrl.duration, true);
      flashHandle("start");
      flashHandle("end");
    }

    function nudgePlayhead(delta) {
      if (!isVisible()) return;
      ensureSourceView();
      scrubPreviewTo(getCurrentTime() + delta);
    }

    function clientXToSec(clientX) {
      const track = el(cfg.trackId);
      if (!track || ctrl.duration <= 0) return 0;
      const rect = track.getBoundingClientRect();
      if (rect.width <= 0) return 0;
      const frac = Math.max(0, Math.min(1, (clientX - rect.left) / rect.width));
      return frac * ctrl.duration;
    }

    function tick(now) {
      ctrl.rafId = 0;
      if (!isVisible() || !isPreviewActive()) return;
      if (ctrl.mode === "video") {
        const video = el(cfg.videoId);
        if (video && isFinite(video.duration)) {
          if (!ctrl.dragMode) {
            if (!video.paused && isTrimmed() && (video.currentTime >= ctrl.end - 0.02 || video.currentTime < ctrl.start - 0.05)) {
              video.currentTime = ctrl.start;
            }
            ctrl.playhead = Math.max(0, Math.min(ctrl.duration, video.currentTime || 0));
            updatePlayheadUI();
          }
          if (!video.paused) {
            setPlayButtonVisual(true);
            ctrl.rafId = requestAnimationFrame(tick);
          } else {
            setPlayButtonVisual(false);
          }
        }
      } else if (ctrl.mode === "anim") {
        if (ctrl.animPlaying && !ctrl.dragMode) {
          const dt = ctrl.lastRafTs ? Math.min(0.25, (now - ctrl.lastRafTs) / 1000) : 0;
          ctrl.lastRafTs = now;
          const span = Math.max(0.1, ctrl.end - ctrl.start);
          let next = ctrl.playhead + dt;
          if (next < ctrl.start || next >= ctrl.end) {
            next = ctrl.start + ((next - ctrl.start) % span + span) % span;
          }
          ctrl.playhead = next;
          updatePlayheadUI();
          if (isTrimmed() && !ctrl.animFrameDriven) {
            ctrl.animFrameDriven = true;
            ctrl.lastAnimPlaySec = -1;
          }
          if (ctrl.animFrameDriven) {
            const qSec = quantizeAnimSec(ctrl.playhead);
            if (qSec !== ctrl.lastAnimPlaySec) {
              ctrl.lastAnimPlaySec = qSec;
              ctrl.animPendingReq = { sec: qSec, exact: false };
              flushAnimFrameFetch();
            }
          }
          ctrl.rafId = requestAnimationFrame(tick);
        }
      }
    }

    function ensureRaf() {
      if (!ctrl.rafId && isVisible() && isPreviewActive()) {
        ctrl.lastRafTs = performance.now();
        ctrl.rafId = requestAnimationFrame(tick);
      }
    }

    function configure(duration, mode) {
      ctrl.duration = Math.max(0, Number(duration) || 0);
      ctrl.mode = mode || "none";
      ctrl.start = 0;
      ctrl.end = ctrl.duration;
      ctrl.playhead = 0;
      ctrl.animPlaying = true;
      ctrl.animScrubbing = false;
      ctrl.animFrameDriven = false;
      ctrl.lastAnimPlaySec = -1;
      ctrl.animPendingReq = null;
      ctrl.videoPendingSeek = null;
      ctrl.userPausedVideo = false;
      ctrl.animFrameUrl = "";
      ctrl.dragMode = null;
      buildRuler();
      updateVisuals();

      // Load filmstrip sprite asynchronously behind track overlays
      const spriteEl = cfg.filmstripImgId ? el(cfg.filmstripImgId) : null;
      if (spriteEl) {
        ctrl.filmstripToken += 1;
        const tok = ctrl.filmstripToken;
        const stripUrl = mode !== "none" && cfg.getFilmstripUrl ? cfg.getFilmstripUrl() : "";
        if (!stripUrl) {
          spriteEl.classList.add("hidden");
          spriteEl.removeAttribute("src");
        } else {
          spriteEl.classList.add("hidden");
          const loader = new Image();
          loader.onload = () => {
            if (ctrl.filmstripToken === tok) {
              spriteEl.src = stripUrl;
              spriteEl.classList.remove("hidden");
            }
          };
          loader.onerror = () => {
            if (ctrl.filmstripToken === tok) {
              spriteEl.classList.add("hidden");
            }
          };
          loader.src = stripUrl;
        }
      }
      if (mode === "video") {
        const video = el(cfg.videoId);
        setPlayButtonVisual(Boolean(video && !video.paused));
      } else if (mode === "anim") {
        setPlayButtonVisual(true);
        ensureRaf();
      } else {
        setPlayButtonVisual(false);
      }
    }

    function bind() {
      if (ctrl.initialized) return;
      ctrl.initialized = true;

      const track = el(cfg.trackId);
      const ruler = el(cfg.rulerId);
      const hoverLine = el(cfg.hoverLineId);
      const hoverTip = el(cfg.hoverTipId);
      const startHandle = track?.querySelector(".trim-handle-start");
      const endHandle = track?.querySelector(".trim-handle-end");

      const showHover = (clientX) => {
        if (!track || ctrl.duration <= 0 || ctrl.dragMode) return;
        const rect = track.getBoundingClientRect();
        const frac = Math.max(0, Math.min(1, (clientX - rect.left) / Math.max(1, rect.width)));
        const sec = frac * ctrl.duration;
        if (hoverLine) {
          hoverLine.style.left = `${frac * 100}%`;
          hoverLine.classList.remove("hidden");
        }
        if (hoverTip) {
          hoverTip.style.left = `${Math.max(4, Math.min(96, frac * 100))}%`;
          hoverTip.textContent = formatTimelineTime(sec, true);
          hoverTip.classList.remove("hidden");
        }
      };

      const hideHover = () => {
        if (hoverLine) hoverLine.classList.add("hidden");
        if (hoverTip) hoverTip.classList.add("hidden");
      };

      const onPointerDown = (e) => {
        if (e.button !== 0 || ctrl.duration <= 0) return;
        e.preventDefault();
        hideHover();
        ensureSourceView();
        const handleEl = e.target.closest?.(".trim-handle");
        if (handleEl?.dataset.handle === "start") {
          ctrl.dragMode = "start";
          startHandle?.classList.add("is-dragging");
        } else if (handleEl?.dataset.handle === "end") {
          ctrl.dragMode = "end";
          endHandle?.classList.add("is-dragging");
        } else {
          ctrl.dragMode = "playhead";
          scrubPreviewTo(clientXToSec(e.clientX), false);
        }
        try { e.currentTarget.setPointerCapture(e.pointerId); } catch (_) {}
      };

      const onPointerMove = (e) => {
        if (!ctrl.dragMode) {
          showHover(e.clientX);
          return;
        }
        const t = clientXToSec(e.clientX);
        if (ctrl.dragMode === "start") {
          const s = Math.max(0, Math.min(ctrl.end - 0.1, Number(t.toFixed(2))));
          setRange(s, ctrl.end, true);
          scrubPreviewTo(s, false);
        } else if (ctrl.dragMode === "end") {
          const en = Math.max(ctrl.start + 0.1, Math.min(ctrl.duration, Number(t.toFixed(2))));
          setRange(ctrl.start, en, true);
          scrubPreviewTo(en, false);
        } else if (ctrl.dragMode === "playhead") {
          scrubPreviewTo(t, false);
        }
      };

      const onPointerUp = (e) => {
        if (!ctrl.dragMode) return;
        const settledSec = ctrl.playhead;
        ctrl.dragMode = null;
        startHandle?.classList.remove("is-dragging");
        endHandle?.classList.remove("is-dragging");
        try { e.currentTarget.releasePointerCapture(e.pointerId); } catch (_) {}
        scrubPreviewTo(settledSec, true);
      };

      if (track) {
        track.addEventListener("pointerdown", onPointerDown);
        track.addEventListener("pointermove", onPointerMove);
        track.addEventListener("pointerup", onPointerUp);
        track.addEventListener("pointercancel", onPointerUp);
        track.addEventListener("pointerleave", hideHover);
      }
      if (ruler) {
        ruler.addEventListener("pointerdown", (e) => {
          if (e.button !== 0 || ctrl.duration <= 0) return;
          e.preventDefault();
          hideHover();
          ensureSourceView();
          ctrl.dragMode = "playhead";
          scrubPreviewTo(clientXToSec(e.clientX), false);
          try { ruler.setPointerCapture(e.pointerId); } catch (_) {}
        });
        ruler.addEventListener("pointermove", onPointerMove);
        ruler.addEventListener("pointerup", onPointerUp);
        ruler.addEventListener("pointercancel", onPointerUp);
        ruler.addEventListener("pointerleave", hideHover);
      }

      el(cfg.playBtnId)?.addEventListener("click", togglePlay);
      el(cfg.useStartBtnId)?.addEventListener("click", markStart);
      el(cfg.useEndBtnId)?.addEventListener("click", markEnd);
      el(cfg.resetBtnId)?.addEventListener("click", resetTrim);

      const syncFromInputs = () => {
        ensureSourceView();
        const sVal = parseFloat(el(cfg.startInputId)?.value);
        const eVal = parseFloat(el(cfg.endInputId)?.value);
        setRange(Number.isFinite(sVal) ? sVal : 0, Number.isFinite(eVal) ? eVal : ctrl.duration, true);
      };
      el(cfg.startInputId)?.addEventListener("change", syncFromInputs);
      el(cfg.endInputId)?.addEventListener("change", syncFromInputs);

      const video = el(cfg.videoId);
      if (video) {
        video.addEventListener("play", () => {
          if (ctrl.mode === "video" && isVisible()) {
            setPlayButtonVisual(true);
            ensureRaf();
          }
        });
        video.addEventListener("pause", () => {
          if (ctrl.mode === "video") {
            setPlayButtonVisual(false);
            ctrl.playhead = Math.max(0, Math.min(ctrl.duration, video.currentTime || 0));
            updatePlayheadUI();
          }
        });
        video.addEventListener("seeked", () => {
          if (ctrl.mode !== "video") return;
          if (ctrl.videoPendingSeek !== null) {
            const pend = ctrl.videoPendingSeek;
            ctrl.videoPendingSeek = null;
            applyVideoSeek(pend.sec, pend.exact);
            return;
          }
          if (!ctrl.dragMode) {
            ctrl.playhead = Math.max(0, Math.min(ctrl.duration, video.currentTime || 0));
            updatePlayheadUI();
          }
        });
        video.addEventListener("timeupdate", () => {
          if (ctrl.mode !== "video" || !isVisible() || !isPreviewActive() || !isFinite(video.duration)) return;
          if (!video.paused && !ctrl.dragMode && isTrimmed() && (video.currentTime >= ctrl.end - 0.02 || video.currentTime < ctrl.start - 0.05)) {
            video.currentTime = ctrl.start;
          }
          if (!ctrl.dragMode) {
            ctrl.playhead = Math.max(0, Math.min(ctrl.duration, video.currentTime || 0));
            updatePlayheadUI();
          }
        });
        video.addEventListener("loadedmetadata", () => {
          if (ctrl.mode === "video" && isVisible()) {
            ctrl.playhead = Math.max(0, Math.min(ctrl.duration, video.currentTime || 0));
            updatePlayheadUI();
          }
        });
      }
    }

    return {
      configure,
      bind,
      updateVisuals,
      updatePlayheadUI,
      togglePlay,
      markStart,
      markEnd,
      resetTrim,
      nudgePlayhead,
      isVisible,
      ensureRaf,
      isAnimScrubbing: () => ctrl.mode === "anim" && (ctrl.animScrubbing || ctrl.animFrameDriven) && Boolean(ctrl.animFrameUrl),
      isVideoPausedByUser: () => ctrl.userPausedVideo,
      getAnimFrameUrl: () => ctrl.animFrameUrl,
      syncInactiveView: () => {
        if (ctrl.rafId) {
          cancelAnimationFrame(ctrl.rafId);
          ctrl.rafId = 0;
        }
        setPlayButtonVisual(false);
      },
      syncActiveView: () => {
        if (ctrl.mode === "anim") {
          setPlayButtonVisual(ctrl.animPlaying);
          if (ctrl.animPlaying) ensureRaf();
        } else if (ctrl.mode === "video") {
          const video = el(cfg.videoId);
          setPlayButtonVisual(Boolean(video && !video.paused));
          if (video && !video.paused) ensureRaf();
        }
      },
      resetAnimScrub: () => {
        if (ctrl.mode === "anim") {
          ctrl.animPlaying = true;
          ctrl.animScrubbing = false;
          ctrl.animFrameDriven = false;
          ctrl.lastAnimPlaySec = -1;
          ctrl.animPendingReq = null;
          ctrl.animFrameUrl = "";
          setPlayButtonVisual(true);
          ensureRaf();
        }
      },
      pauseAnimTick: () => {
        if (ctrl.rafId) {
          cancelAnimationFrame(ctrl.rafId);
          ctrl.rafId = 0;
        }
      },
    };
  }

  const mainTrimCtrl = createTimelineTrimController({
    barId: "trimBar",
    rulerId: "trimRuler",
    trackId: "trimTrack",
    cutLeftId: "trimCutLeft",
    cutRightId: "trimCutRight",
    fillId: "trimFill",
    startTipId: "trimStartTip",
    endTipId: "trimEndTip",
    hoverLineId: "trimHoverLine",
    hoverTipId: "trimHoverTip",
    playheadId: "trimPlayhead",
    playBtnId: "editorTrimPlayBtn",
    readoutId: "trimPlayheadReadout",
    clipLenId: "trimClipLen",
    useStartBtnId: "useStartBtn",
    useEndBtnId: "useEndBtn",
    startInputId: "trimStartInput",
    endInputId: "trimEndInput",
    resetBtnId: "trimResetBtn",
    videoId: "previewVideo",
    imageId: "previewImage",
    filmstripImgId: "trimFilmstripSprite",
    getFilmstripUrl: () => state.app?.source
      ? `/media/source-filmstrip?v=${state.app.source_version}`
      : "",
    getAnimSourceUrl: () => state.app?.source_url || "",
    getAnimFrameUrl: (sec, exact) => state.app?.source
      ? `/media/source-frame?t=${Number(sec).toFixed(3)}&v=${state.app.source_version}${exact ? "" : "&fast=1"}`
      : "",
    isPreviewActive: () => state.activeNav === "converter" && state.viewMode === "source" && !state.cropMode,
    onInteract: () => {
      if (state.viewMode !== "source") {
        state.viewMode = "source";
        renderApp(state.app);
      }
    },
    onChange: () => {
      markDirty(false);
    },
  });

  const emoteTrimCtrl = createTimelineTrimController({
    barId: "emoteTrimBar",
    rulerId: "emoteTrimRuler",
    trackId: "emoteTrimTrack",
    cutLeftId: "emoteTrimCutLeft",
    cutRightId: "emoteTrimCutRight",
    fillId: "emoteTrimFill",
    startTipId: "emoteTrimStartTip",
    endTipId: "emoteTrimEndTip",
    hoverLineId: "emoteTrimHoverLine",
    hoverTipId: "emoteTrimHoverTip",
    playheadId: "emoteTrimPlayhead",
    playBtnId: "emoteTrimPlayBtn",
    readoutId: "emoteTrimPlayheadReadout",
    clipLenId: "emoteTrimClipLen",
    useStartBtnId: "emoteUseStartBtn",
    useEndBtnId: "emoteUseEndBtn",
    startInputId: "emoteTrimStartInput",
    endInputId: "emoteTrimEndInput",
    resetBtnId: "emoteTrimResetBtn",
    videoId: "emotePreviewVideo",
    imageId: "emotePreviewImg",
    filmstripImgId: "emoteTrimFilmstripSprite",
    getFilmstripUrl: () => state.emote.data?.source
      ? `/media/emote/source-filmstrip?v=${state.emote.data.source_version}`
      : "",
    getAnimSourceUrl: () => state.emote.data?.source_url || "",
    getAnimFrameUrl: (sec, exact) => state.emote.data?.source
      ? `/media/emote/source-frame?t=${Number(sec).toFixed(3)}&v=${state.emote.data.source_version}${exact ? "" : "&fast=1"}`
      : "",
    isPreviewActive: () => state.activeNav === "emote" && state.emote.viewTab === "preview" && !state.emote.cropMode,
    onInteract: () => {
      if (state.emote.viewTab !== "preview") {
        state.emote.viewTab = "preview";
        renderEmoteStudio();
      }
    },
    onChange: (s, e) => {
      state.emote.trimStart = s;
      state.emote.trimEnd = e;
      updateEmote7tvFramesBadge();
      markEmoteDirty(false);
    },
  });

  function updateTrimFill() {
    mainTrimCtrl.updateVisuals();
  }

  function getEffectiveLimitInfo() {
    const defaultKey = state.app?.settings?.discord_tier || "none";
    const defaultTier = DISCORD_TIERS[defaultKey] || DISCORD_TIERS.none;
    if ($("targetToggle").checked) {
      const val = parseFloat($("targetValueInput").value);
      if (val > 0) {
        const kb = Math.round(state.targetUnit === "MB" ? val * 1024 : val);
        const unitLabel = `${Number(val.toFixed(2))} ${state.targetUnit}`;
        return {
          active: true,
          kind: "custom",
          target_kb: kb,
          label: unitLabel,
          shortLabel: unitLabel,
          tierName: "Custom",
          defaultTier,
        };
      }
    }
    const tier = DISCORD_TIERS[state.activeDiscordTier] || DISCORD_TIERS.none;
    if (tier.key !== "none" && tier.targetKb) {
      return {
        active: true,
        kind: "discord",
        tier: tier.key,
        target_kb: tier.targetKb,
        label: `${tier.limitLabel} (${tier.label})`,
        shortLabel: tier.limitLabel,
        tierName: tier.label,
        defaultTier,
      };
    }
    return {
      active: false,
      kind: "none",
      target_kb: null,
      label: "",
      shortLabel: "",
      tierName: "",
      defaultTier,
    };
  }

  function renderLimitUI() {
    const lim = getEffectiveLimitInfo();
    const customOn = $("targetToggle").checked;
    setActivePill($("discordTierPills"), (b) => !customOn && b.dataset.tier === state.activeDiscordTier);

    const banner = $("convertLimitBanner");
    const textEl = $("convertLimitText");
    const toggleBtn = $("toggleLimitBypassBtn");
    if (!banner || !textEl || !toggleBtn) return;

    if (lim.active) {
      banner.classList.remove("hidden", "is-bypassed");
      textEl.textContent = lim.kind === "discord"
        ? `Limited to ${lim.shortLabel} · ${lim.tierName}`
        : `Limited to ${lim.shortLabel} · Custom`;
      toggleBtn.textContent = "No limit";
    } else if (lim.defaultTier.key !== "none") {
      banner.classList.remove("hidden");
      banner.classList.add("is-bypassed");
      textEl.textContent = "No size limit for this clip";
      toggleBtn.textContent = `Limit to ${lim.defaultTier.limitLabel}`;
    } else {
      banner.classList.add("hidden");
      banner.classList.remove("is-bypassed");
    }
    updateConvertButtonLabel();
  }

  function initDefaultsForSource(src) {
    state.cropMode = false;
    state.cropRatio = null;
    state.crop = null;
    state.cropDrag = null;
    state.cropOverlayRect = null;
    $("cropBar").classList.add("hidden");
    $("cropOverlay").classList.add("hidden");
    setActivePill($("cropRatioPills"), (b) => b.dataset.ratio === "");
    updateCropIndicator();

    $("widthInput").value = "";
    $("heightInput").value = "";
    $("widthInput").placeholder = String(src.width);
    $("heightInput").placeholder = String(src.height);
    $("scaleRange").value = "100";
    setActivePill($("widthPills"), (b) => b.dataset.width === "");
    updateScaleMeta();

    const isVideo = src.kind === "video";
    const isAnimImg = (src.kind === "gif" || src.kind === "webp") && src.is_animated;
    if ((isVideo || isAnimImg) && src.duration && src.duration > 0.2) {
      const dur = Number(src.duration.toFixed(2));
      $("trimBar").classList.remove("hidden");
      mainTrimCtrl.configure(dur, isVideo ? "video" : "anim");
    } else {
      $("trimBar").classList.add("hidden");
      mainTrimCtrl.configure(0, "none");
    }

    $("animTrimField").classList.add("hidden");

    const isSeq = src.kind === "sequence";
    const isStatic = src.kind === "image";
    $("fpsField").classList.toggle("hidden", isSeq || isStatic);
    const origFpsLabel = src.fps
      ? String(Number(src.fps.toFixed(src.fps % 1 === 0 ? 0 : 1)))
      : "Orig";
    $("fpsInput").value = "";
    $("fpsInput").placeholder = origFpsLabel;
    $("fpsInput").title = src.fps ? `Original frame rate: ${origFpsLabel} fps` : "Original frame rate";
    setActivePill($("fpsPills"), (b) => b.dataset.fps === "");
    const origFpsPill = $("fpsPills").querySelector('.pill[data-fps=""]');
    if (origFpsPill) {
      origFpsPill.title = src.fps ? `Original (${origFpsLabel} fps)` : "Original frame rate";
    }
    $("speedField").classList.toggle("hidden", isStatic);
    $("dropFramesWrap").classList.toggle("hidden", isStatic);
    $("boomerangWrap").classList.toggle("hidden", isStatic);
    $("boomerangToggle").checked = false;
    $("targetToggle").checked = false;
    $("targetControls").classList.add("hidden");
    $("autoDownscaleToggle").checked = true;
    state.activeDiscordTier = state.app?.settings?.discord_tier || "none";
    $("frameDelayField").classList.toggle("hidden", !isSeq);
    if (isSeq) {
      $("frameDelayInput").value = String(src.frames?.[0]?.delay_ms || 100);
      $("moreOptionsDetails").open = true;
    }
    const editItem = state.app?.editing_library_item || null;
    state.outputFormat = editItem && editItem.name.toLowerCase().endsWith(".gif") ? "gif" : "webp";
    state.prevLosslessBeforeGif = false;
    state.selectedFrameIndex = 0;
    state.hasConverted = false;
    state.settingsDirty = false;
    state.customNameDirty = false;
    state.savedOutputInfo = null;
    state.saveStatusStale = false;
    $("convertError").classList.add("hidden");
    $("convertError").textContent = "";
    $("convertProgress").classList.add("hidden");
    hideDownloadStatus(true);
    updateOutputFormatUI();
    updateFitModeVisibility();
    renderLimitUI();
  }

  function renderSequenceStrip(src) {
    const bar = $("sequenceBar");
    const strip = $("sequenceStrip");
    if (!src || src.kind !== "sequence" || !src.frames?.length) {
      bar.classList.add("hidden");
      return;
    }
    bar.classList.remove("hidden");
    strip.innerHTML = "";
    const count = src.frames.length;
    if (state.selectedFrameIndex >= count) {
      state.selectedFrameIndex = Math.max(0, count - 1);
    }
    src.frames.forEach((frame, idx) => {
      const card = document.createElement("div");
      card.className = `seq-frame${idx === state.selectedFrameIndex ? " active" : ""}`;

      const img = document.createElement("img");
      img.className = "seq-thumb";
      img.src = `/media/thumb/${idx}?v=${state.app.source_version}`;
      img.alt = frame.filename;
      img.title = `Preview frame ${idx + 1} (${frame.filename})`;
      img.addEventListener("click", () => {
        state.selectedFrameIndex = idx;
        state.viewMode = "source";
        renderSequenceStrip(src);
        renderPreview();
      });

      const ctrls = document.createElement("div");
      ctrls.className = "seq-controls";

      const leftBtn = document.createElement("button");
      leftBtn.type = "button";
      leftBtn.className = "seq-btn";
      leftBtn.textContent = "‹";
      leftBtn.title = "Move left";
      leftBtn.disabled = idx === 0;
      leftBtn.addEventListener("click", () => reorderSequence(idx, idx - 1));

      const label = document.createElement("span");
      label.className = "seq-idx";
      label.textContent = String(idx + 1);

      const rightBtn = document.createElement("button");
      rightBtn.type = "button";
      rightBtn.className = "seq-btn";
      rightBtn.textContent = "›";
      rightBtn.title = "Move right";
      rightBtn.disabled = idx === count - 1;
      rightBtn.addEventListener("click", () => reorderSequence(idx, idx + 1));

      const delBtn = document.createElement("button");
      delBtn.type = "button";
      delBtn.className = "seq-btn btn-intent-danger";
      delBtn.textContent = "×";
      delBtn.title = "Remove frame";
      delBtn.disabled = count <= 1;
      delBtn.addEventListener("click", () => removeSequenceFrame(idx));

      ctrls.append(leftBtn, label, rightBtn, delBtn);
      card.append(img, ctrls);
      strip.appendChild(card);
    });
  }

  async function reorderSequence(fromIdx, toIdx) {
    const frames = state.app?.source?.frames || [];
    if (toIdx < 0 || toIdx >= frames.length) return;
    const order = frames.map((_, i) => i);
    const [moved] = order.splice(fromIdx, 1);
    order.splice(toIdx, 0, moved);
    const data = await apiFetch("/api/sequence/update", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ order }),
    });
    if (state.selectedFrameIndex === fromIdx) {
      state.selectedFrameIndex = toIdx;
    }
    markDirty(false);
    renderApp(data);
  }

  async function removeSequenceFrame(idx) {
    const data = await apiFetch("/api/sequence/update", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ remove_index: idx }),
    });
    if (state.selectedFrameIndex >= idx && state.selectedFrameIndex > 0) {
      state.selectedFrameIndex -= 1;
    }
    markDirty(false);
    renderApp(data);
  }

  function renderPreview() {
    const src = state.app?.source;
    const out = state.app?.output;
    const video = $("previewVideo");
    const img = $("previewImage");
    const placeholder = $("previewPlaceholder");

    if (!src) {
      video.classList.add("hidden");
      img.classList.add("hidden");
      placeholder.classList.add("hidden");
      return;
    }

    if (state.viewMode === "output" && out) {
      $("cropOverlay").classList.add("hidden");
      mainTrimCtrl.syncInactiveView();
      video.pause();
      video.classList.add("hidden");
      placeholder.classList.add("hidden");
      img.src = state.app.output_url;
      img.setAttribute("data-src", state.app.output_url);
      img.classList.remove("hidden");
      return;
    }

    if (src.kind === "video") {
      img.classList.add("hidden");
      placeholder.classList.add("hidden");
      const targetSrc = state.app.source_url;
      if (video.getAttribute("data-src") !== targetSrc) {
        video.setAttribute("data-src", targetSrc);
        video.src = targetSrc;
      }
      video.classList.remove("hidden");
      mainTrimCtrl.syncActiveView();
    } else if (src.kind === "sequence") {
      video.pause();
      video.classList.add("hidden");
      placeholder.classList.add("hidden");
      const safeIdx = Math.max(0, Math.min(state.selectedFrameIndex, (src.frames?.length || 1) - 1));
      img.src = `/media/frame/${safeIdx}?v=${state.app.source_version}`;
      img.classList.remove("hidden");
    } else {
      video.pause();
      video.classList.add("hidden");
      placeholder.classList.add("hidden");
      const targetUrl = mainTrimCtrl.isAnimScrubbing()
        ? mainTrimCtrl.getAnimFrameUrl()
        : state.app.source_url;
      if (img.getAttribute("data-src") !== targetUrl) {
        img.setAttribute("data-src", targetUrl);
        img.src = targetUrl;
      }
      img.classList.remove("hidden");
      mainTrimCtrl.syncActiveView();
    }
    if (state.cropMode) {
      requestAnimationFrame(() => syncCropOverlayBounds());
    }
  }

  function syncSettingsUI(appData) {
    const settings = appData.settings || {};
    const folders = appData.library_folders || [];
    const theme = settings.theme || "dark";
    applyTheme(theme);

    $("cookiesSelect").value = settings.cookies_browser || "";
    $("saveDirInput").value = settings.save_dir || "";
    $("libraryDirInput").value = settings.library_dir || "";
    $("autoSaveToggle").checked = Boolean(settings.auto_save_on_convert);
    $("autoCopyToggle").checked = Boolean(settings.auto_copy_on_convert);
    $("checkUpdatesStartupToggle").checked = settings.check_updates_on_startup !== false;
    $("libraryHoverPlayToggle").checked = settings.library_hover_play !== false;
    $("filenameModeSelect").value = settings.filename_mode || "original";
    $("filenamePrefixInput").value = settings.filename_prefix || "ezwebp";
    $("filenamePrefixField").classList.toggle("hidden", (settings.filename_mode || "original") !== "prefix");

    const target = settings.default_save_target || "library";
    setActiveSeg($("defaultSaveTargetSeg"), (b) => b.dataset.target === target);
    setActiveSeg($("settingsThemeSeg"), (b) => b.dataset.theme === theme);
    const tierKey = settings.discord_tier || "none";
    setActiveSeg($("settingsDiscordTierSeg"), (b) => b.dataset.tier === tierKey);
    $("defaultLibFolderField").classList.toggle("hidden", target !== "library");
    populateFolderSelect($("defaultLibFolderSelect"), folders, settings.default_library_folder || "");

    // Converter footer save controls (always show all 3: Save to Library, Quick Save, Save As...)
    populateFolderSelect(
      $("saveFolderSelect"),
      folders,
      $("saveFolderSelect").dataset.userPicked === "1"
        ? $("saveFolderSelect").value
        : (settings.default_library_folder || "")
    );

    $("libraryCountBadge").textContent = String(appData.library_total || 0);

    const ver = appData.version || "1.0.0";
    $("settingsVersionBadge").textContent = `v${ver}`;
    $("settingsCurrentVer").textContent = `EzWEBP v${ver}`;
  }

  function renderApp(appData) {
    state.app = appData;
    if (appData.capabilities?.desktop_mode) {
      enableDesktopChrome();
    }
    syncSettingsUI(appData);

    const hasSource = Boolean(appData.source);
    if (state.activeNav === "converter") {
      $("landingView").classList.toggle("hidden", hasSource);
      $("editorView").classList.toggle("hidden", !hasSource);
      $("headerUrlForm").classList.toggle("hidden", !hasSource);
    }

    if (!hasSource) {
      state.lastSourceId = null;
      state.viewMode = "source";
      state.hasConverted = false;
      state.settingsDirty = false;
      state.savedOutputInfo = null;
      state.saveStatusStale = false;
      state.cropMode = false;
      state.cropRatio = null;
      state.crop = null;
      $("cropBar").classList.add("hidden");
      $("cropOverlay").classList.add("hidden");
      $("editingLibPill").classList.add("hidden");
      $("editLibActions").classList.add("hidden");
      $("addSourceToLibBtn").classList.add("hidden");
      state.sourceAddedToLib = false;
      $("downloadSourceBtn").classList.add("hidden");
      $("sendToEmoteBtn").classList.add("hidden");
      updateCropIndicator();
      const v = $("previewVideo");
      v.pause();
      v.removeAttribute("data-src");
      v.removeAttribute("src");
      v.load();
      return;
    }

    const src = appData.source;
    const editItem = appData.editing_library_item || null;
    $("editingLibPill").classList.toggle("hidden", !editItem);
    if (editItem) {
      $("editingLibLabel").textContent = editItem.name;
      $("editingLibLabel").title = editItem.rel_path;
    }
    const dlSrcBtn = $("downloadSourceBtn");
    if (src && src.kind !== "sequence" && !editItem) {
      const ext = getSourceExtension(src);
      $("downloadSourceLabel").textContent = `Save ${ext}`;
      dlSrcBtn.title = `Save original ${ext} file without converting`;
      dlSrcBtn.classList.remove("hidden");
    } else {
      dlSrcBtn.classList.add("hidden");
    }
    $("sendToEmoteBtn").classList.toggle("hidden", !(src && src.kind !== "sequence"));

    const sourceId = appData.source_id || `${src.path}:${src.kind}`;
    if (state.lastSourceId !== sourceId) {
      state.lastSourceId = sourceId;
      state.viewMode = "source";
      state.sourceAddedToLib = false;
      delete $("saveFolderSelect").dataset.userPicked;
      $("saveFolderSelect").value = appData.settings?.default_library_folder || "";
      initDefaultsForSource(src);
      if (editItem) {
        $("outputNameInput").value = `${editItem.stem}_edited`;
      }
    } else if (src.kind === "sequence") {
      if (state.crop) {
        state.crop = normalizeCropRect(state.crop, src);
      }
      const dims = getEffectiveSourceDims() || src;
      $("widthInput").placeholder = String(dims.width);
      $("heightInput").placeholder = String(dims.height);
    }

    const addSrcBtn = $("addSourceToLibBtn");
    const showAddSrc = isSourceWebp(src) && !editItem;
    addSrcBtn.classList.toggle("hidden", !showAddSrc);
    if (showAddSrc) {
      $("addSourceToLibLabel").textContent = state.sourceAddedToLib ? "Added ✓" : "Add to Library";
    }

    const clipPills = $("clipPills");
    const clips = appData.clips || [];
    if (clips.length > 1) {
      clipPills.innerHTML = "";
      clips.forEach((clip) => {
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = `pill${clip.index === appData.active_clip_index ? " active" : ""}`;
        btn.textContent = `Clip ${clip.index + 1}`;
        btn.title = clip.title || clip.filename;
        btn.addEventListener("click", async () => {
          try {
            const next = await apiFetch("/api/select-clip", {
              method: "POST",
              headers: { "Content-Type": "application/json" },
              body: JSON.stringify({ index: clip.index }),
            });
            state.viewMode = "source";
            renderApp(next);
          } catch (err) {
            showToast(err.message);
          }
        });
        clipPills.appendChild(btn);
      });
      clipPills.classList.remove("hidden");
    } else {
      clipPills.classList.add("hidden");
    }

    const out = appData.output;
    const outFmt = out?.output_format === "gif" ? "gif" : "webp";
    $("tabOutput").textContent = outFmt === "gif" ? "GIF Output" : "WebP Output";
    $("outputCompareLabel").textContent = outFmt === "gif" ? "GIF" : "WebP";
    $("tabOutput").disabled = !out;
    if (!out && state.viewMode === "output") {
      state.viewMode = "source";
    }
    $("tabSource").classList.toggle("active", state.viewMode === "source");
    $("tabSource").setAttribute("aria-selected", String(state.viewMode === "source"));
    $("tabOutput").classList.toggle("active", state.viewMode === "output");
    $("tabOutput").setAttribute("aria-selected", String(state.viewMode === "output"));

    $("sourceStats").textContent = formatSourceStats(src);
    updateCropIndicator();
    $("compareArrow").classList.toggle("hidden", !out);
    $("outputCompareItem").classList.toggle("hidden", !out);
    $("savingsPill").classList.toggle("hidden", !out);
    renderSaveMenu();

    if (out) {
      if (!state.customNameDirty || !$("outputNameInput").value.trim()) {
        const stem = editItem
          ? `${editItem.stem}_edited`
          : (appData.suggested_name || "output.webp").replace(/\.(webp|gif)$/i, "");
        $("outputNameInput").value = stem;
      }
      $("outputStats").textContent = formatStats(out);
      const pill = $("savingsPill");
      if (out.savings_pct >= 0) {
        pill.textContent = `-${out.savings_pct.toFixed(1)}%`;
        pill.classList.remove("larger");
      } else {
        pill.textContent = `+${Math.abs(out.savings_pct).toFixed(1)}%`;
        pill.classList.add("larger");
      }
      const warnEl = $("warningInline");
      const lim = getEffectiveLimitInfo();
      if (out.warnings && out.warnings.length) {
        warnEl.textContent = out.warnings[0];
        warnEl.title = out.warnings.join("\n");
        warnEl.classList.remove("hidden");
      } else if (lim.active && out.file_size <= lim.target_kb * 1024) {
        const extra = (out.used_scale_factor < 1 || out.final_quality !== parseInt($("qualityRange").value, 10))
          ? ` · q=${out.final_quality}${out.used_scale_factor < 1 ? ` · ${Math.round(out.used_scale_factor * 100)}%` : ""}`
          : "";
        warnEl.textContent = `✓ Fits ${lim.shortLabel} limit${extra}`;
        warnEl.title = `Output fits under ${lim.label}`;
        warnEl.classList.remove("hidden");
      } else if (out.used_scale_factor < 1 || out.final_quality !== parseInt($("qualityRange").value, 10)) {
        warnEl.textContent = `Auto-opt q=${out.final_quality}${out.used_scale_factor < 1 ? ` · ${Math.round(out.used_scale_factor * 100)}%` : ""}`;
        warnEl.classList.remove("hidden");
      } else {
        warnEl.classList.add("hidden");
      }
    } else {
      $("warningInline").classList.add("hidden");
    }

    renderSequenceStrip(src);
    renderPreview();
    updateConvertButtonLabel();
  }

  function showDownloadStatus(onEditor, pct, msg, isError = false) {
    const banner = onEditor ? $("stageStatus") : $("landingStatus");
    const fill = onEditor ? $("stageProgressFill") : $("landingProgressFill");
    const text = onEditor ? $("stageStatusText") : $("landingStatusText");
    banner.classList.remove("hidden");
    banner.classList.toggle("error", isError);
    fill.style.width = `${Math.max(0, Math.min(100, pct))}%`;
    text.textContent = msg;
  }

  function hideDownloadStatus(onEditor) {
    const banner = onEditor ? $("stageStatus") : $("landingStatus");
    banner.classList.add("hidden");
    banner.classList.remove("error");
  }

  async function handleFetchUrl(rawUrl, fromEditor) {
    const url = (rawUrl || "").trim();
    if (!url || state.busyDownload) return;
    state.busyDownload = true;
    const btn = fromEditor ? $("headerFetchBtn") : $("heroFetchBtn");
    btn.disabled = true;
    showDownloadStatus(fromEditor, 6, "Starting download...");

    try {
      const { job_id } = await apiFetch("/api/download", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ url }),
      });
      const updated = await pollJob(job_id, (pct, msg) => {
        showDownloadStatus(fromEditor, pct, msg);
      });
      hideDownloadStatus(false);
      hideDownloadStatus(true);
      $("heroUrlInput").value = "";
      $("headerUrlInput").value = "";
      state.viewMode = "source";
      switchNav("converter");
      renderApp(updated);
      showToast("Media loaded");
    } catch (err) {
      showDownloadStatus(fromEditor, 0, err.message, true);
    } finally {
      state.busyDownload = false;
      btn.disabled = false;
    }
  }

  async function uploadFiles(fileList, append = false) {
    if (!fileList || !fileList.length) return;
    if (state.cropMode) setCropMode(false);
    const form = new FormData();
    Array.from(fileList).forEach((f) => form.append("files", f));
    const onEditor = Boolean(state.app?.source);
    if (state.activeNav === "library") switchNav("converter");
    showDownloadStatus(onEditor, 50, append ? "Adding frames..." : "Loading files...");
    try {
      const data = await apiFetch(append ? "/api/upload?append=1" : "/api/upload", {
        method: "POST",
        body: form,
      });
      hideDownloadStatus(false);
      hideDownloadStatus(true);
      renderApp(data);
    } catch (err) {
      showDownloadStatus(onEditor, 0, err.message, true);
    }
  }

  async function handleOpenFiles() {
    if (hasBridge()) {
      try {
        const paths = await window.pywebview.api.open_files();
        if (!paths || !paths.length) return;
        const data = await apiFetch("/api/load-local", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ paths }),
        });
        switchNav("converter");
        renderApp(data);
        return;
      } catch (err) {
        console.warn("Native open dialog failed, falling back to browser picker:", err);
        $("fileInput").value = "";
        $("fileInput").click();
        return;
      }
    }
    $("fileInput").value = "";
    $("fileInput").click();
  }

  async function handleAddFrames() {
    if (hasBridge()) {
      try {
        const paths = await window.pywebview.api.open_files();
        if (!paths || !paths.length) return;
        const data = await apiFetch("/api/load-local", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ paths, append: true }),
        });
        renderApp(data);
        return;
      } catch (err) {
        console.warn("Native open dialog failed, falling back to browser picker:", err);
        $("addFramesInput").value = "";
        $("addFramesInput").click();
        return;
      }
    }
    $("addFramesInput").value = "";
    $("addFramesInput").click();
  }

  function gatherConvertOptions() {
    const src = state.app?.source;
    const wRaw = $("widthInput").value.trim();
    const hRaw = $("heightInput").value.trim();
    const fpsRaw = $("fpsInput").value.trim();
    const activeSpeedBtn = $("speedPills").querySelector(".pill.active");
    const speed = activeSpeedBtn ? parseFloat(activeSpeedBtn.dataset.speed) : 1.0;

    let loop = 0;
    const loopSel = $("loopSelect").value;
    if (loopSel === "1") loop = 1;
    else if (loopSel === "custom") loop = Math.max(1, parseInt($("loopCustomInput").value, 10) || 2);

    const lim = getEffectiveLimitInfo();
    const opts = {
      width: wRaw ? parseInt(wRaw, 10) : null,
      height: hRaw ? parseInt(hRaw, 10) : null,
      keep_aspect: state.keepAspect,
      fit_mode: state.fitMode,
      quality: parseInt($("qualityRange").value, 10) || 75,
      effort: state.effort,
      lossless: $("losslessToggle").checked,
      fps: fpsRaw ? parseFloat(fpsRaw) : null,
      drop_every: parseInt($("dropFramesSelect").value, 10) || 0,
      target_kb: lim.active ? lim.target_kb : null,
      target_label: lim.active ? lim.label : "",
      auto_downscale: lim.kind === "discord" ? true : $("autoDownscaleToggle").checked,
      speed,
      loop,
      reverse: $("reverseToggle").checked,
      boomerang: $("boomerangToggle").checked,
      output_format: state.outputFormat,
      frame_delay_ms: parseInt($("frameDelayInput").value, 10) || 100,
    };

    const crop = getActiveCrop();
    if (crop) {
      opts.crop_x = crop.x;
      opts.crop_y = crop.y;
      opts.crop_w = crop.w;
      opts.crop_h = crop.h;
    }

    if (!$("trimBar").classList.contains("hidden")) {
      const st = parseFloat($("trimStartInput").value);
      const en = parseFloat($("trimEndInput").value);
      if (!isNaN(st) && st > 0) opts.start_time = st;
      if (!isNaN(en) && en > 0 && src?.duration && en < src.duration - 0.05) opts.end_time = en;
    }

    return opts;
  }

  async function handleConvert(applyMode = null) {
    if (!state.app?.source || state.busyConvert) return;
    const editItem = state.app?.editing_library_item || null;
    const effectiveMode = applyMode || (editItem ? "replace" : "");

    // Fast path when editing a Library item and output is already up-to-date
    if (editItem && state.hasConverted && !state.settingsDirty) {
      if (effectiveMode === "copy") {
        try {
          const copyName = $("outputNameInput").value.trim() || `${editItem.stem}_edited`;
          const res = await apiFetch("/api/quick-save", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
              filename: copyName,
              destination: "library",
              folder: editItem.folder,
            }),
          });
          if (res.state) {
            state.app = res.state;
            syncSettingsUI(res.state);
          }
          const folder = res.item.folder || editItem.folder;
          state.savedOutputInfo = {
            label: folder ? `Saved copy to ${folder}` : "Saved copy to Library",
            actionLabel: "View",
            actionFn: () => {
              state.libFolder = folder || "__all__";
              switchNav("library");
            },
          };
          state.saveStatusStale = false;
          $("saveMoreDetails").open = false;
          renderSaveMenu();
          triggerCopyReadyAnimation();
          showToast(`Saved copy ${res.item.name}`);
        } catch (err) {
          showToast(err.message);
        }
        return;
      }
      if (effectiveMode === "replace") {
        try {
          const res = await apiFetch("/api/library/items/replace", { method: "POST" });
          if (res.state) {
            state.app = res.state;
            syncSettingsUI(res.state);
          }
          const folder = res.item.folder || editItem.folder;
          state.savedOutputInfo = {
            label: "Changes saved",
            actionLabel: "View",
            actionFn: () => {
              state.libFolder = folder || "__all__";
              switchNav("library");
            },
          };
          state.saveStatusStale = false;
          $("saveMoreDetails").open = false;
          renderSaveMenu();
          triggerCopyReadyAnimation();
          showToast(`Saved changes to ${res.item.name}`);
        } catch (err) {
          showToast(err.message);
        }
        return;
      }
    }

    state.busyConvert = true;
    state.savedOutputInfo = null;
    state.saveStatusStale = false;
    $("convertBtn").disabled = true;
    $("saveAsCopyBtn").disabled = true;
    $("saveCopyPrimaryBtn").disabled = true;
    $("cancelConvertBtn").disabled = false;
    $("cancelConvertBtn").textContent = "Cancel";
    $("convertError").classList.add("hidden");
    $("convertProgress").classList.remove("hidden");
    $("convertProgressFill").style.width = "8%";
    const lim = getEffectiveLimitInfo();
    $("convertStatusText").textContent = editItem
      ? "Saving changes..."
      : (lim.active ? `Optimizing for ${lim.label}...` : "Starting conversion...");

    try {
      const opts = gatherConvertOptions();
      if (editItem && effectiveMode) {
        opts.apply_to_library = effectiveMode;
        if (effectiveMode === "copy") {
          opts.save_name = $("outputNameInput").value.trim() || `${editItem.stem}_edited`;
          opts.save_folder = editItem.folder;
        }
      }
      const { job_id } = await apiFetch("/api/convert", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(opts),
      });
      state.activeConvertJobId = job_id;
      const updated = await pollJob(job_id, (pct, msg) => {
        $("convertProgressFill").style.width = `${Math.max(8, Math.min(100, pct))}%`;
        $("convertStatusText").textContent = msg || "Encoding...";
      });
      state.viewMode = "output";
      state.hasConverted = true;
      state.settingsDirty = false;
      state.saveStatusStale = false;

      if (updated.saved_edit?.destination === "library_replace") {
        const folder = updated.saved_edit.folder || "";
        state.savedOutputInfo = {
          label: "Changes saved",
          actionLabel: "View",
          actionFn: () => {
            state.libFolder = folder || "__all__";
            switchNav("library");
          },
        };
        $("saveMoreDetails").open = false;
      } else if (updated.saved_edit?.destination === "library") {
        const folder = updated.saved_edit.folder || "";
        state.savedOutputInfo = {
          label: folder ? `Saved copy to ${folder}` : "Saved copy to Library",
          actionLabel: "View",
          actionFn: () => {
            state.libFolder = folder || "__all__";
            switchNav("library");
          },
        };
        $("saveMoreDetails").open = false;
      } else if (updated.last_auto_saved?.destination === "library") {
        const folder = updated.last_auto_saved.folder || "";
        state.savedOutputInfo = {
          label: folder ? `Auto-saved to ${folder}` : "Auto-saved to Library",
          actionLabel: "View",
          actionFn: () => {
            state.libFolder = folder || "__all__";
            switchNav("library");
          },
        };
        $("saveMoreDetails").open = false;
      } else if (updated.last_auto_saved?.saved_path) {
        const sp = updated.last_auto_saved.saved_path;
        state.savedOutputInfo = {
          label: "Auto-saved to folder",
          actionLabel: hasBridge() ? "Show" : null,
          actionFn: hasBridge() ? () => window.pywebview.api.reveal_in_explorer(sp) : null,
        };
        $("saveMoreDetails").open = false;
      } else {
        state.savedOutputInfo = null;
        $("saveMoreDetails").open = true;
      }

      renderApp(updated);
      $("convertProgress").classList.add("hidden");
      let autoCopied = false;
      if (updated.settings?.auto_copy_on_convert) {
        try {
          await apiFetch("/api/output/copy", { method: "POST" });
          autoCopied = true;
          const btn = $("copyOutputBtn");
          const lbl = $("copyOutputLabel");
          lbl.textContent = "Copied!";
          btn.classList.add("copied");
          setTimeout(() => {
            lbl.textContent = "Copy";
            btn.classList.remove("copied");
          }, 1500);
        } catch (_) {}
      }
      triggerCopyReadyAnimation();
      showToast(
        autoCopied
          ? `Ready & copied · ${formatBytes(updated.output?.file_size)}`
          : `Ready · ${formatBytes(updated.output?.file_size)}`
      );
      maybeQueueFirstConvertPopouts(updated);
    } catch (err) {
      $("convertProgress").classList.add("hidden");
      if (err && err.cancelled) {
        showToast("Conversion cancelled");
      } else {
        $("convertError").textContent = err.message;
        $("convertError").classList.remove("hidden");
      }
    } finally {
      state.busyConvert = false;
      state.activeConvertJobId = null;
      $("convertBtn").disabled = false;
      $("saveAsCopyBtn").disabled = false;
      $("saveCopyPrimaryBtn").disabled = false;
      $("cancelConvertBtn").disabled = false;
      $("cancelConvertBtn").textContent = "Cancel";
      updateConvertButtonLabel();
    }
  }

  function getDesiredFilename() {
    const ext = state.outputFormat === "gif" ? ".gif" : ".webp";
    const raw = $("outputNameInput").value.trim().replace(/\.(webp|gif)$/i, "").trim();
    if (raw) return `${raw}${ext}`;
    const suggested = (state.app?.suggested_name || `output${ext}`).replace(/\.(webp|gif)$/i, "");
    return `${suggested}${ext}`;
  }

  function getSourceExtension(src) {
    const raw = (src?.filename || src?.path || "").trim();
    const m = raw.match(/\.([a-z0-9]{2,5})$/i);
    return m ? m[1].toUpperCase() : "Original";
  }

  function isSourceWebp(src) {
    if (!src || src.kind === "sequence") return false;
    if (src.kind === "webp") return true;
    return (src.filename || src.path || "").toLowerCase().endsWith(".webp");
  }

  async function handleAddSourceToLibrary() {
    const src = state.app?.source;
    if (!isSourceWebp(src)) return;
    const btn = $("addSourceToLibBtn");
    btn.disabled = true;
    try {
      const res = await apiFetch("/api/source/save-library", {
        method: "POST",
        body: JSON.stringify({
          filename: $("outputNameInput").value.trim() || undefined,
          folder: $("saveFolderSelect").value,
        }),
      });
      state.sourceAddedToLib = true;
      renderApp(res.state);
      showToast(
        res.folder ? `Added to ${res.folder}` : "Added to Library",
        "View in Library",
        () => setActiveNav("library")
      );
    } catch (err) {
      showToast(err?.message || "Could not add WebP to Library.");
    } finally {
      btn.disabled = false;
    }
  }

  async function handleSaveOriginal() {
    const src = state.app?.source;
    if (!src || src.kind === "sequence") return;
    const ext = getSourceExtension(src);
    const suggested = src.filename || (src.path ? src.path.split(/[\\/]/).pop() : `original.${ext.toLowerCase()}`);
    if (hasBridge() && typeof window.pywebview.api.save_source === "function") {
      try {
        const res = await window.pywebview.api.save_source(suggested);
        if (res?.cancelled) return;
        if (res?.error) {
          showToast(res.error);
          return;
        }
        showToast(
          `Saved ${res.ext || ext}`,
          "Show in Folder",
          () => window.pywebview.api.reveal_in_explorer(res.saved_path)
        );
      } catch (err) {
        showToast(err?.message || "Could not save original file.");
      }
    } else {
      const a = document.createElement("a");
      a.href = `/media/source?download=1&name=${encodeURIComponent(suggested)}&v=${state.app.source_version}`;
      a.download = suggested;
      document.body.appendChild(a);
      a.click();
      a.remove();
      showToast(`Downloading ${ext}...`);
    }
  }

  async function handleSaveAs() {
    if (!state.app?.output) return;
    const suggested = getDesiredFilename();
    if (hasBridge()) {
      try {
        const res = await window.pywebview.api.save_output(suggested);
        if (res?.cancelled) return;
        if (res?.error) {
          showToast(res.error);
          return;
        }
        showToast("Saved", "Show in Folder", () => window.pywebview.api.reveal_in_explorer(res.saved_path));
      } catch (err) {
        showToast(err?.message || "Could not open save dialog.");
      }
    } else {
      const a = document.createElement("a");
      a.href = `/media/output?download=1&name=${encodeURIComponent(suggested)}&v=${state.app.output_version}`;
      a.download = suggested;
      document.body.appendChild(a);
      a.click();
      a.remove();
      showToast("Download started");
    }
  }

  async function handleSaveToLibrary() {
    if (!state.app?.output) return;
    const payload = {
      filename: getDesiredFilename(),
      destination: "library",
      folder: $("saveFolderSelect").value,
    };
    try {
      const res = await apiFetch("/api/quick-save", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload),
      });
      if (res.state) {
        state.app = res.state;
        syncSettingsUI(res.state);
      }
      const label = res.folder ? `Saved to ${res.folder}` : "Saved to Library";
      state.savedOutputInfo = {
        label,
        actionLabel: "View",
        actionFn: () => {
          state.libFolder = res.folder || "__all__";
          switchNav("library");
        },
      };
      state.saveStatusStale = false;
      $("saveMoreDetails").open = false;
      renderSaveMenu();
      showToast(label);
    } catch (err) {
      showToast(err.message);
    }
  }

  async function handleCopyOutput() {
    if (!state.app?.output) return;
    const btn = $("copyOutputBtn");
    const lbl = $("copyOutputLabel");
    try {
      await apiFetch("/api/output/copy", { method: "POST" });
      btn.classList.remove("ready-pop");
      lbl.textContent = "Copied!";
      btn.classList.add("copied");
      setTimeout(() => {
        lbl.textContent = "Copy";
        btn.classList.remove("copied");
      }, 1400);
      showToast("Copied to clipboard");
    } catch (err) {
      showToast(`Copy failed: ${err.message}`);
    }
  }

  async function handleQuickSave() {
    if (!state.app?.output) return;
    const payload = {
      filename: getDesiredFilename(),
      destination: "custom",
    };
    try {
      const res = await apiFetch("/api/quick-save", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload),
      });
      if (res.state) {
        state.app = res.state;
        syncSettingsUI(res.state);
      }
      const sp = res.saved_path;
      state.savedOutputInfo = {
        label: "Saved to folder",
        actionLabel: hasBridge() ? "Show" : null,
        actionFn: hasBridge() ? () => window.pywebview.api.reveal_in_explorer(sp) : null,
      };
      state.saveStatusStale = false;
      $("saveMoreDetails").open = false;
      renderSaveMenu();
      showToast("Saved to folder");
    } catch (err) {
      showToast(err.message);
    }
  }

  async function patchSettings(patch) {
    try {
      const updated = await apiFetch("/api/settings", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(patch),
      });
      state.app = updated;
      syncSettingsUI(updated);
      if (state.activeNav === "library" && "library_dir" in patch) {
        loadLibrary();
      }
    } catch (err) {
      showToast(err.message);
    }
  }

  // ---------------- Library ----------------

  async function loadLibrary() {
    try {
      const params = new URLSearchParams({
        folder: state.libFolder,
        q: state.libSearch,
        sort: state.libSort,
      });
      const data = await apiFetch(`/api/library?${params.toString()}`);
      state.libData = data;
      $("libraryCountBadge").textContent = String(data.total_count || 0);
      renderLibrary(data);
    } catch (err) {
      showToast(`Library error: ${err.message}`);
    }
  }

  function resetBulkDeleteArm() {
    clearTimeout(state.bulkDeleteTimer);
    state.bulkDeleteTimer = null;
    state.bulkDeleteArmed = false;
    const btn = $("bulkDeleteBtn");
    if (btn) {
      btn.textContent = "Delete";
      btn.classList.remove("confirm-armed");
    }
  }

  function updateBulkBar() {
    const visibleItems = state.libData?.items || [];
    if (visibleItems.length === 0 && state.libSelectMode) {
      state.libSelectMode = false;
      state.libSelected.clear();
      resetBulkDeleteArm();
    }
    const on = state.libSelectMode;
    $("libraryBulkBar").classList.toggle("hidden", !on);
    $("librarySelectBtn").classList.toggle("active", on);
    $("librarySelectBtn").textContent = on ? "Done" : "Select";
    $("librarySelectBtn").disabled = visibleItems.length === 0 && !on;

    const visibleSet = new Set(visibleItems.map((it) => it.rel_path));
    // Prune any selections no longer in view
    for (const p of Array.from(state.libSelected)) {
      if (!visibleSet.has(p)) state.libSelected.delete(p);
    }

    const count = state.libSelected.size;
    $("bulkCountLabel").textContent = `${count} selected`;
    $("bulkMoveBtn").disabled = count === 0;
    $("bulkDeleteBtn").disabled = count === 0;
    if (count === 0) resetBulkDeleteArm();

    const allSelected = visibleItems.length > 0 && count === visibleItems.length;
    $("bulkSelectAllBtn").textContent = allSelected ? "Clear" : "Select All";
  }

  function getActiveLibraryImportFolder() {
    const f = state.libFolder || "";
    if (!f || f === "__all__" || f === "__favorites__") return "";
    return f;
  }

  async function onLibraryImported(res) {
    if (res?.state) renderApp(res.state);
    await loadLibrary();
    const count = Number(res?.count || 0);
    const dest = res?.folder ? res.folder : "Library";
    const skipNote = res?.skipped ? ` (${res.skipped} skipped)` : "";
    showToast(`Added ${count} ${count === 1 ? "item" : "items"} to ${dest}${skipNote}`);
  }

  async function uploadLibraryImportFiles(fileList) {
    const files = Array.from(fileList || []);
    if (!files.length) return;
    const fd = new FormData();
    fd.append("folder", getActiveLibraryImportFolder());
    files.forEach((f) => fd.append("files", f, f.name));
    try {
      const resp = await fetch("/api/library/import", { method: "POST", body: fd });
      const data = await resp.json().catch(() => ({}));
      if (!resp.ok) throw new Error(data.error || "Could not add files to Library.");
      await onLibraryImported(data);
    } catch (err) {
      showToast(err?.message || "Could not add files to Library.");
    }
  }

  async function handleLibraryImport() {
    if (hasBridge() && typeof window.pywebview.api.open_library_import_files === "function") {
      try {
        const paths = await window.pywebview.api.open_library_import_files();
        if (!paths || !paths.length) return;
        const res = await apiFetch("/api/library/import", {
          method: "POST",
          body: JSON.stringify({
            paths,
            folder: getActiveLibraryImportFolder(),
          }),
        });
        await onLibraryImported(res);
      } catch (err) {
        showToast(err?.message || "Could not add files to Library.");
      }
    } else {
      $("libraryImportInput").click();
    }
  }

  function setSelectMode(enabled) {
    state.libSelectMode = Boolean(enabled);
    if (!state.libSelectMode) {
      state.libSelected.clear();
    }
    resetBulkDeleteArm();
    state.renamingItemPath = null;
    updateBulkBar();
    if (state.libData) renderLibrary(state.libData);
  }

  function toggleItemSelection(relPath) {
    resetBulkDeleteArm();
    if (state.libSelected.has(relPath)) state.libSelected.delete(relPath);
    else state.libSelected.add(relPath);
    updateBulkBar();
    if (state.libData) renderLibrary(state.libData);
  }

  function openMoveModal() {
    const count = state.libSelected.size;
    if (!count || !state.libData) return;
    $("moveModalTitle").textContent = `Move ${count} item${count === 1 ? "" : "s"}`;
    const list = $("moveFolderList");
    list.innerHTML = "";

    const makeOption = (label, folderVal, itemCount) => {
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "move-folder-option";
      const lbl = document.createElement("span");
      lbl.textContent = label;
      const cnt = document.createElement("span");
      cnt.className = "move-folder-count";
      cnt.textContent = String(itemCount);
      btn.append(lbl, cnt);
      btn.addEventListener("click", async () => {
        await moveSelectedItems(folderVal, false);
      });
      return btn;
    };

    list.appendChild(makeOption("Unsorted", "", state.libData.root_count || 0));
    list.appendChild(makeOption("Emotes", "Emotes", state.libData.emotes_count || 0));
    (state.libData.folders || []).forEach((f) => {
      list.appendChild(makeOption(f.name, f.name, f.count || 0));
    });

    $("moveNewFolderInput").value = "";
    $("moveModal").classList.remove("hidden");
  }

  function closeMoveModal() {
    $("moveModal").classList.add("hidden");
  }

  async function moveSelectedItems(targetFolder, createIfMissing = false) {
    const relPaths = Array.from(state.libSelected);
    if (!relPaths.length) return;
    try {
      const res = await apiFetch("/api/library/items/move-batch", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          rel_paths: relPaths,
          target_folder: targetFolder,
          create_if_missing: createIfMissing,
        }),
      });
      closeMoveModal();
      state.libSelected.clear();
      state.libSelectMode = false;
      if (res.state) {
        state.app = res.state;
        syncSettingsUI(res.state);
      }
      await loadLibrary();
      const destLabel = res.target_folder || "Unsorted";
      showToast(`Moved ${res.moved_count} WebP${res.moved_count === 1 ? "" : "s"} to ${destLabel}`);
    } catch (err) {
      showToast(err.message);
    }
  }

  async function deleteSelectedItems() {
    const relPaths = Array.from(state.libSelected);
    if (!relPaths.length) return;
    if (!state.bulkDeleteArmed) {
      state.bulkDeleteArmed = true;
      const btn = $("bulkDeleteBtn");
      btn.textContent = `Confirm delete (${relPaths.length})?`;
      btn.classList.add("confirm-armed");
      clearTimeout(state.bulkDeleteTimer);
      state.bulkDeleteTimer = setTimeout(resetBulkDeleteArm, 3000);
      return;
    }
    resetBulkDeleteArm();
    try {
      const res = await apiFetch("/api/library/items/delete-batch", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ rel_paths: relPaths }),
      });
      state.libSelected.clear();
      state.libSelectMode = false;
      if (res.state) {
        state.app = res.state;
        syncSettingsUI(res.state);
      }
      await loadLibrary();
      showToast(`Deleted ${res.deleted_count} item${res.deleted_count === 1 ? "" : "s"}`);
    } catch (err) {
      showToast(err.message);
    }
  }

  async function toggleLibraryFavorite(relPath, btnEl = null) {
    try {
      const res = await apiFetch("/api/library/items/favorite", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ rel_path: relPath }),
      });
      if (btnEl) {
        btnEl.classList.toggle("active", Boolean(res.favorite));
        btnEl.textContent = res.favorite ? "★" : "☆";
        btnEl.classList.add("pop");
        setTimeout(() => btnEl.classList.remove("pop"), 180);
      }
      if (state.lightboxItem?.rel_path === relPath) {
        state.lightboxItem.favorite = Boolean(res.favorite);
        $("lightboxFavBtn").classList.toggle("active", Boolean(res.favorite));
        $("lightboxFavBtn").setAttribute("aria-pressed", String(Boolean(res.favorite)));
        $("lightboxFavBtn").textContent = res.favorite ? "★" : "☆";
      }
      if (res.state) {
        state.app = res.state;
        syncSettingsUI(res.state);
      }
      await loadLibrary();
    } catch (err) {
      showToast(err.message);
    }
  }

  function renderLibrary(data) {
    const folders = data.folders || [];
    const items = data.items || [];

    // Update rail counts & active states
    $("railAllCount").textContent = String(data.all_items_count ?? data.total_count ?? 0);
    $("railFavCount").textContent = String(data.favorites_count || 0);
    $("railUnsortedCount").textContent = String(data.root_count || 0);
    $("railEmotesCount").textContent = String(data.emotes_count || 0);
    $("railAllBtn").classList.toggle("active", state.libFolder === "__all__");
    $("railFavBtn").classList.toggle("active", state.libFolder === "__favorites__");
    $("railUnsortedBtn").classList.toggle("active", state.libFolder === "");
    $("railEmotesBtn").classList.toggle("active", state.libFolder === "Emotes");

    // Folder list
    const list = $("railFoldersList");
    list.innerHTML = "";
    folders.forEach((f) => {
      const row = document.createElement("div");
      row.className = `rail-folder-row${state.libFolder === f.name ? " active" : ""}`;

      if (state.renamingFolder === f.name) {
        const form = document.createElement("form");
        form.className = "new-folder-form";
        form.style.width = "100%";
        const input = document.createElement("input");
        input.type = "text";
        input.className = "input input-xs new-folder-input";
        input.value = f.name;
        input.maxLength = 64;
        const okBtn = document.createElement("button");
        okBtn.type = "submit";
        okBtn.className = "btn btn-primary btn-xs";
        okBtn.textContent = "OK";
        form.append(input, okBtn);
        form.addEventListener("submit", async (e) => {
          e.preventDefault();
          const newName = input.value.trim();
          state.renamingFolder = null;
          if (!newName || newName === f.name) {
            renderLibrary(data);
            return;
          }
          try {
            const res = await apiFetch("/api/library/folders/rename", {
              method: "POST",
              headers: { "Content-Type": "application/json" },
              body: JSON.stringify({ old_name: f.name, new_name: newName }),
            });
            if (state.libFolder === f.name) state.libFolder = res.folder.name;
            if (res.state) {
              state.app = res.state;
              syncSettingsUI(res.state);
            }
            loadLibrary();
          } catch (err) {
            showToast(err.message);
            loadLibrary();
          }
        });
        input.addEventListener("keydown", (e) => {
          if (e.key === "Escape") {
            state.renamingFolder = null;
            renderLibrary(data);
          }
        });
        row.appendChild(form);
        list.appendChild(row);
        setTimeout(() => { input.focus(); input.select(); }, 0);
        return;
      }

      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "rail-item";
      const lbl = document.createElement("span");
      lbl.className = "rail-item-label";
      lbl.textContent = f.name;
      const cnt = document.createElement("span");
      cnt.className = "rail-count";
      cnt.textContent = String(f.count || 0);
      btn.append(lbl, cnt);
      btn.addEventListener("click", () => {
        state.libFolder = f.name;
        loadLibrary();
      });

      const actions = document.createElement("div");
      actions.className = "rail-folder-actions";
      const renBtn = document.createElement("button");
      renBtn.type = "button";
      renBtn.className = "rail-action-btn btn-intent-edit";
      renBtn.title = "Rename folder";
      renBtn.textContent = "✎";
      renBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        state.renamingFolder = f.name;
        renderLibrary(data);
      });
      const delBtn = document.createElement("button");
      delBtn.type = "button";
      delBtn.className = "rail-action-btn danger btn-intent-danger";
      delBtn.title = "Delete folder";
      delBtn.textContent = "×";
      delBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        openDeleteFolderModal(f);
      });
      actions.append(renBtn, delBtn);

      row.append(btn, actions);

      // Drag-to-folder drop target
      row.addEventListener("dragover", (e) => {
        if (!state.draggingItemPath) return;
        e.preventDefault();
        row.classList.add("drop-target");
      });
      row.addEventListener("dragleave", () => row.classList.remove("drop-target"));
      row.addEventListener("drop", async (e) => {
        row.classList.remove("drop-target");
        if (!state.draggingItemPath) return;
        e.preventDefault();
        e.stopPropagation();
        const itemPath = state.draggingItemPath;
        state.draggingItemPath = null;
        if (state.libSelectMode && state.libSelected.has(itemPath) && state.libSelected.size > 1) {
          await moveSelectedItems(f.name, false);
        } else {
          await moveLibraryItem(itemPath, f.name);
        }
      });

      list.appendChild(row);
    });

    // Title
    if (state.libFolder === "__all__") $("libraryTitle").textContent = "All Items";
    else if (state.libFolder === "__favorites__") $("libraryTitle").textContent = "Favorites";
    else if (state.libFolder === "Emotes") $("libraryTitle").textContent = "Emotes";
    else if (state.libFolder === "") $("libraryTitle").textContent = "Unsorted";
    else $("libraryTitle").textContent = state.libFolder;

    // Open in explorer button visibility (desktop only)
    $("openLibraryFolderBtn").classList.toggle("hidden", !hasBridge());

    // Cards
    const grid = $("libraryGrid");
    const empty = $("libraryEmpty");
    grid.innerHTML = "";
    if (!items.length) {
      empty.classList.remove("hidden");
      if (state.libSearch) {
        $("libraryEmptyTitle").textContent = "No matching items found";
        $("libraryEmptySub").textContent = "Try a different search term.";
      } else if (state.libFolder === "Emotes") {
        $("libraryEmptyTitle").textContent = "No emotes yet";
        $("libraryEmptySub").textContent = "Make an emote in Emote Maker — it auto-saves here.";
      } else if (state.libFolder === "__favorites__") {
        $("libraryEmptyTitle").textContent = "No favorites yet";
        $("libraryEmptySub").textContent = "Star any saved item to keep it handy here.";
      } else {
        $("libraryEmptyTitle").textContent = "No saved items here yet";
        $("libraryEmptySub").textContent = "Convert a video, GIF, or image sequence and click Save to Library.";
      }
      return;
    }
    empty.classList.add("hidden");

    const cacheBust = Date.now();
    updateBulkBar();

    items.forEach((item) => {
      const isSelected = state.libSelected.has(item.rel_path);
      const card = document.createElement("article");
      card.className = `lib-card${state.libSelectMode ? " selectable" : ""}${isSelected ? " selected" : ""}`;
      card.draggable = true;
      card.addEventListener("dragstart", (e) => {
        state.draggingItemPath = item.rel_path;
        card.classList.add("dragging");
        try {
          e.dataTransfer.setData("text/x-ezwebp-item", item.rel_path);
          e.dataTransfer.effectAllowed = "move";
        } catch (_) {}
      });
      card.addEventListener("dragend", () => {
        state.draggingItemPath = null;
        card.classList.remove("dragging");
        document.querySelectorAll(".drop-target").forEach((el) => el.classList.remove("drop-target"));
      });

      const thumbWrap = document.createElement("div");
      thumbWrap.className = "lib-thumb-wrap";
      const img = document.createElement("img");
      img.className = "lib-thumb";
      img.loading = "lazy";
      img.alt = item.name;
      const isAnimated = (item.frame_count || 1) > 1;
      const hoverPlay = state.app?.settings?.library_hover_play !== false;
      const animUrl = `/media/library/${encodeRelPath(item.rel_path)}?t=${cacheBust}`;
      if (isAnimated && hoverPlay) {
        const staticUrl = `/media/library-frame/0?rel_path=${encodeURIComponent(item.rel_path)}&thumb=card&t=${cacheBust}`;
        img.src = staticUrl;
        card.addEventListener("mouseenter", () => {
          img.src = animUrl;
          card.classList.add("is-playing");
        });
        card.addEventListener("mouseleave", () => {
          img.src = staticUrl;
          card.classList.remove("is-playing");
        });
      } else {
        img.src = animUrl;
      }
      thumbWrap.appendChild(img);

      if (state.libFolder === "__all__" && item.folder) {
        const tag = document.createElement("span");
        tag.className = "lib-folder-tag";
        tag.textContent = item.folder;
        thumbWrap.appendChild(tag);
      }

      if (item.format === "gif" || item.name.toLowerCase().endsWith(".gif")) {
        const fmtTag = document.createElement("span");
        fmtTag.className = "lib-format-badge";
        fmtTag.textContent = "GIF";
        thumbWrap.appendChild(fmtTag);
      }

      if (isAnimated && hoverPlay) {
        const playBadge = document.createElement("span");
        playBadge.className = "lib-anim-badge";
        playBadge.textContent = "▶";
        thumbWrap.appendChild(playBadge);
      }

      if (state.libSelectMode) {
        const check = document.createElement("span");
        check.className = "lib-select-check";
        check.textContent = "✓";
        thumbWrap.appendChild(check);
      }

      thumbWrap.addEventListener("click", () => {
        if (state.libSelectMode) {
          toggleItemSelection(item.rel_path);
        } else {
          openLightbox(item);
        }
      });

      const body = document.createElement("div");
      body.className = "lib-card-body";

      // Inline renameable filename (disabled while in Select mode so clicking selects)
      if (!state.libSelectMode && state.renamingItemPath === item.rel_path) {
        const rInput = document.createElement("input");
        rInput.type = "text";
        rInput.className = "input lib-card-rename-input";
        rInput.value = item.stem;
        rInput.spellcheck = false;
        let committed = false;
        const commitRename = async () => {
          if (committed) return;
          committed = true;
          const nextStem = rInput.value.trim();
          state.renamingItemPath = null;
          if (!nextStem || nextStem === item.stem) {
            renderLibrary(data);
            return;
          }
          await renameLibraryItem(item.rel_path, nextStem);
        };
        rInput.addEventListener("keydown", (e) => {
          if (e.key === "Enter") {
            e.preventDefault();
            commitRename();
          } else if (e.key === "Escape") {
            committed = true;
            state.renamingItemPath = null;
            renderLibrary(data);
          }
        });
        rInput.addEventListener("blur", commitRename);
        body.appendChild(rInput);
        setTimeout(() => { rInput.focus(); rInput.select(); }, 0);
      } else {
        const nameEl = document.createElement("div");
        nameEl.className = "lib-card-name";
        nameEl.textContent = item.name;
        nameEl.title = state.libSelectMode ? item.name : `${item.name} — click to rename`;
        nameEl.addEventListener("click", () => {
          if (state.libSelectMode) {
            toggleItemSelection(item.rel_path);
          } else {
            state.renamingItemPath = item.rel_path;
            renderLibrary(data);
          }
        });
        body.appendChild(nameEl);
      }

      // Full-width metadata line (never clipped by action buttons)
      const metaEl = document.createElement("div");
      metaEl.className = "lib-card-meta";
      const dimTxt = item.width && item.height ? `${item.width}×${item.height} · ` : "";
      const framesTxt = (item.frame_count || 1) > 1 ? ` · ${item.frame_count}f` : "";
      metaEl.textContent = `${dimTxt}${formatBytes(item.file_size)}${framesTxt}`;
      body.appendChild(metaEl);

      // Dedicated toolbar row (hidden in Select mode to keep multi-select clean)
      if (!state.libSelectMode) {
        const toolbar = document.createElement("div");
        toolbar.className = "lib-card-toolbar";

        const leftGroup = document.createElement("div");
        leftGroup.className = "lib-card-toolbar-left";

        const copyBtn = document.createElement("button");
        copyBtn.type = "button";
        copyBtn.className = "lib-copy-btn btn-intent-save";
        copyBtn.title = "Copy file to clipboard";
        copyBtn.textContent = "Copy";
        copyBtn.addEventListener("click", () => copyLibraryItem(item.rel_path, copyBtn));
        leftGroup.appendChild(copyBtn);

        if ((item.frame_count || 1) > 1) {
          const trimBtn = document.createElement("button");
          trimBtn.type = "button";
          trimBtn.className = "btn btn-ghost btn-xs btn-intent-edit";
          trimBtn.title = "Trim animation frames";
          trimBtn.textContent = "Trim";
          trimBtn.addEventListener("click", () => openTrimModal(item.rel_path));
          leftGroup.appendChild(trimBtn);
        }

        const editBtn = document.createElement("button");
        editBtn.type = "button";
        editBtn.className = "btn btn-ghost btn-xs btn-intent-edit";
        editBtn.title = "Open in Editor";
        editBtn.textContent = "Edit";
        editBtn.addEventListener("click", () => openLibraryItemInConverter(item.rel_path));
        leftGroup.appendChild(editBtn);

        const rightGroup = document.createElement("div");
        rightGroup.className = "lib-card-toolbar-right";

        const favBtn = document.createElement("button");
        favBtn.type = "button";
        favBtn.className = `btn btn-ghost btn-xs lib-fav-btn${item.favorite ? " active" : ""}`;
        favBtn.title = item.favorite ? "Remove from Favorites" : "Add to Favorites";
        favBtn.textContent = item.favorite ? "★" : "☆";
        favBtn.addEventListener("click", (e) => {
          e.stopPropagation();
          toggleLibraryFavorite(item.rel_path, favBtn);
        });

        const renBtn = document.createElement("button");
        renBtn.type = "button";
        renBtn.className = "btn btn-ghost btn-xs btn-intent-edit";
        renBtn.title = "Rename";
        renBtn.textContent = "✎";
        renBtn.addEventListener("click", () => {
          state.renamingItemPath = item.rel_path;
          renderLibrary(data);
        });

        const delBtn = document.createElement("button");
        delBtn.type = "button";
        delBtn.className = "btn btn-ghost btn-xs btn-intent-danger";
        delBtn.title = "Delete";
        delBtn.textContent = "×";
        delBtn.addEventListener("click", () => deleteLibraryItem(item.rel_path));

        rightGroup.append(favBtn, renBtn, delBtn);
        toolbar.append(leftGroup, rightGroup);
        body.appendChild(toolbar);
      }

      card.append(thumbWrap, body);
      grid.appendChild(card);
    });
  }

  async function copyLibraryItem(relPath, btnEl = null) {
    try {
      await apiFetch("/api/library/items/copy", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ rel_path: relPath }),
      });
      if (btnEl) {
        const orig = btnEl.textContent;
        btnEl.textContent = "Copied!";
        btnEl.classList.add("copied");
        setTimeout(() => {
          btnEl.textContent = orig;
          btnEl.classList.remove("copied");
        }, 1400);
      }
      showToast("Copied to clipboard");
    } catch (err) {
      showToast(`Copy failed: ${err.message}`);
    }
  }

  async function renameLibraryItem(relPath, newStem) {
    try {
      const res = await apiFetch("/api/library/items/rename", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ rel_path: relPath, new_name: newStem }),
      });
      if (res.state) {
        state.app = res.state;
        syncSettingsUI(res.state);
      }
      loadLibrary();
      showToast(`Renamed to ${res.item.name}`);
    } catch (err) {
      showToast(err.message);
      loadLibrary();
    }
  }

  async function moveLibraryItem(relPath, targetFolder) {
    try {
      const res = await apiFetch("/api/library/items/move", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ rel_path: relPath, target_folder: targetFolder }),
      });
      if (res.state) {
        state.app = res.state;
        syncSettingsUI(res.state);
      }
      loadLibrary();
      showToast(targetFolder ? `Moved to ${targetFolder}` : "Moved to Unsorted");
    } catch (err) {
      showToast(err.message);
      loadLibrary();
    }
  }

  // ---------------- Library Trim Editor ----------------

  function setTrimModalPlayVisual(isPlaying) {
    const btn = $("trimPlayBtn");
    if (!btn) return;
    const playIcon = btn.querySelector(".icon-play");
    const pauseIcon = btn.querySelector(".icon-pause");
    if (playIcon) playIcon.classList.toggle("hidden", isPlaying);
    if (pauseIcon) pauseIcon.classList.toggle("hidden", !isPlaying);
    btn.setAttribute("aria-pressed", String(Boolean(isPlaying)));
  }

  function flashTrimModalHandle(which) {
    const track = $("trimModalTrack");
    if (!track) return;
    const h = track.querySelector(which === "start" ? ".trim-handle-start" : ".trim-handle-end");
    if (!h) return;
    h.classList.remove("is-flashing");
    void h.offsetWidth;
    h.classList.add("is-flashing");
    setTimeout(() => h.classList.remove("is-flashing"), 360);
  }

  function frameTimeMs(idx) {
    const durs = state.trimMeta?.durations_ms || [];
    let ms = 0;
    for (let i = 0; i < idx && i < durs.length; i++) ms += (durs[i] || 100);
    return ms;
  }

  function buildTrimModalRuler(meta) {
    const ruler = $("trimModalRuler");
    if (!ruler || !meta) return;
    ruler.innerHTML = "";
    const durs = meta.durations_ms || [];
    const totalDur = Math.max(0.1, durs.reduce((a, b) => a + (b || 100), 0) / 1000);
    const majorStep = pickTimelineTickStep(totalDur);
    const minorDiv = majorStep <= 1 ? 2 : (majorStep === 2 ? 4 : 4);
    const minorStep = majorStep / minorDiv;
    const totalMinors = Math.floor(totalDur / minorStep + 1e-6);
    for (let i = 0; i <= totalMinors; i++) {
      const t = i * minorStep;
      if (t > totalDur + 1e-4) break;
      const pct = Math.max(0, Math.min(100, (t / totalDur) * 100));
      const isMajor = (i % minorDiv === 0);
      const tick = document.createElement("span");
      tick.className = `trim-tick ${isMajor ? "major" : "minor"}`;
      tick.style.left = `${pct}%`;
      ruler.appendChild(tick);
      if (isMajor && pct <= 92) {
        const lbl = document.createElement("span");
        lbl.className = `trim-tick-label${pct <= 1 ? " is-start" : ""}`;
        lbl.style.left = `${pct}%`;
        lbl.textContent = formatTimelineTime(t, majorStep < 1);
        ruler.appendChild(lbl);
      }
    }
    const endTick = document.createElement("span");
    endTick.className = "trim-tick major";
    endTick.style.left = "100%";
    ruler.appendChild(endTick);
    const endLbl = document.createElement("span");
    endLbl.className = "trim-tick-label is-end";
    endLbl.style.left = "100%";
    endLbl.textContent = formatTimelineTime(totalDur, totalDur < 10);
    ruler.appendChild(endLbl);
  }

  function stopTrimPlayback() {
    state.trimPlaying = false;
    clearTimeout(state.trimPlayTimer);
    state.trimPlayTimer = null;
    setTrimModalPlayVisual(false);
  }

  function updateTrimModalPlayheadUI() {
    const meta = state.trimMeta;
    if (!meta) return;
    const maxIdx = Math.max(0, meta.frame_count - 1);
    const ph = Math.max(0, Math.min(maxIdx, state.trimPlayIdx || 0));
    const pct = maxIdx > 0 ? (ph / maxIdx) * 100 : 0;
    const el = $("trimModalPlayhead");
    if (el) el.style.left = `${pct}%`;
    const readout = $("trimModalPlayheadReadout");
    if (readout) {
      readout.textContent = `#${ph + 1} / ${meta.frame_count} · ${formatTimelineTime(frameTimeMs(ph) / 1000, true)}`;
    }
  }

  let trimFrameInFlight = false;
  let trimPendingFrame = null;

  function flushTrimFrameFetch() {
    if (trimFrameInFlight || trimPendingFrame === null) return;
    const meta = state.trimMeta;
    if (!meta) {
      trimPendingFrame = null;
      return;
    }
    const req = trimPendingFrame;
    trimPendingFrame = null;
    const url = `/media/library-frame/${req.idx}?rel_path=${encodeURIComponent(meta.rel_path)}&t=${meta.cache_key}${req.exact ? "" : "&fast=1"}`;
    trimFrameInFlight = true;
    const probe = new Image();
    probe.onload = () => {
      trimFrameInFlight = false;
      if (state.trimMeta && state.trimMeta.cache_key === meta.cache_key) {
        $("trimPreviewImg").src = url;
      }
      if (trimPendingFrame !== null) flushTrimFrameFetch();
    };
    probe.onerror = () => {
      trimFrameInFlight = false;
      if (trimPendingFrame !== null) flushTrimFrameFetch();
    };
    probe.src = url;
  }

  function showTrimFrame(idx, exact = true) {
    const meta = state.trimMeta;
    if (!meta) return;
    const safeIdx = Math.max(0, Math.min(meta.frame_count - 1, idx));
    state.trimPlayIdx = safeIdx;
    updateTrimModalPlayheadUI();
    trimPendingFrame = { idx: safeIdx, exact };
    flushTrimFrameFetch();
  }

  function updateTrimModalUI(scrubFrame = null, exact = true) {
    const meta = state.trimMeta;
    if (!meta) return;
    const maxIdx = Math.max(0, meta.frame_count - 1);
    const s = Math.max(0, Math.min(maxIdx, state.trimStart));
    const e = Math.max(s, Math.min(maxIdx, state.trimEnd));
    state.trimStart = s;
    state.trimEnd = e;

    const leftPct = maxIdx > 0 ? (s / maxIdx) * 100 : 0;
    const rightPct = maxIdx > 0 ? (e / maxIdx) * 100 : 100;
    $("trimModalFill").style.left = `${leftPct}%`;
    $("trimModalFill").style.width = `${Math.max(1.2, rightPct - leftPct)}%`;
    $("trimMaskLeft").style.width = `${leftPct}%`;
    $("trimMaskRight").style.width = `${Math.max(0, 100 - rightPct)}%`;

    const durs = meta.durations_ms || [];
    const startMs = durs.slice(0, s).reduce((a, b) => a + b, 0);
    const endMs = durs.slice(0, e + 1).reduce((a, b) => a + b, 0);
    const keptMs = endMs - startMs;
    const keptCount = e - s + 1;

    $("trimModalStartTip").textContent = `#${s + 1} · ${formatTimelineTime(startMs / 1000, true)}`;
    $("trimModalEndTip").textContent = `#${e + 1} · ${formatTimelineTime(endMs / 1000, true)}`;
    $("trimModalClipLen").textContent = `${keptCount}f · ${(keptMs / 1000).toFixed(1)}s`;
    $("trimModalSummary").textContent = `Keeping ${keptCount} of ${meta.frame_count} frames · ${(keptMs / 1000).toFixed(2)}s`;

    if (scrubFrame !== null) {
      showTrimFrame(scrubFrame, exact);
    } else {
      updateTrimModalPlayheadUI();
    }
  }

  function stepTrimPlayback() {
    if (!state.trimPlaying || !state.trimMeta) return;
    const meta = state.trimMeta;
    let idx = state.trimPlayIdx;
    if (idx < state.trimStart || idx > state.trimEnd) {
      idx = state.trimStart;
    }
    showTrimFrame(idx);
    const delay = Math.max(20, meta.durations_ms[idx] || 100);
    state.trimPlayIdx = idx >= state.trimEnd ? state.trimStart : idx + 1;
    state.trimPlayTimer = setTimeout(stepTrimPlayback, delay);
  }

  async function openTrimModal(relPath) {
    try {
      stopTrimPlayback();
      const meta = await apiFetch(`/api/library/items/frames?rel_path=${encodeURIComponent(relPath)}`);
      meta.cache_key = Date.now();
      state.trimMeta = meta;
      state.trimStart = 0;
      state.trimEnd = Math.max(0, meta.frame_count - 1);
      state.trimPlayIdx = 0;

      $("trimModalTitle").textContent = `Trim ${meta.name}`;
      $("trimCopyNameInput").value = `${meta.stem}_trimmed`;
      $("trimCopyExtLabel").textContent = meta.format === "gif" ? ".gif" : ".webp";

      // Populate filmstrip thumbnails and ruler
      const strip = $("trimFilmstrip");
      strip.innerHTML = "";
      (meta.filmstrip_indices || []).forEach((fIdx) => {
        const img = document.createElement("img");
        img.className = "trim-film-thumb";
        img.alt = "";
        img.src = `/media/library-frame/${fIdx}?rel_path=${encodeURIComponent(meta.rel_path)}&thumb=1&t=${meta.cache_key}`;
        strip.appendChild(img);
      });
      buildTrimModalRuler(meta);

      closeLightbox();
      $("trimModal").classList.remove("hidden");
      updateTrimModalUI(0);
    } catch (err) {
      showToast(`Could not open trim editor: ${err.message}`);
    }
  }

  function closeTrimModal() {
    stopTrimPlayback();
    $("trimModal").classList.add("hidden");
    $("trimPreviewImg").src = "";
    state.trimMeta = null;
  }

  async function applyTrimModal(replace) {
    const meta = state.trimMeta;
    if (!meta) return;
    stopTrimPlayback();
    const copyName = $("trimCopyNameInput").value.trim() || `${meta.stem}_trimmed`;
    try {
      $("trimPreviewImg").src = "";
      $("trimSaveCopyBtn").disabled = true;
      $("trimReplaceBtn").disabled = true;
      const res = await apiFetch("/api/library/items/trim", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          rel_path: meta.rel_path,
          start_frame: state.trimStart,
          end_frame: state.trimEnd,
          replace,
          new_name: replace ? undefined : copyName,
        }),
      });
      if (res.state) {
        state.app = res.state;
        syncSettingsUI(res.state);
      }
      closeTrimModal();
      loadLibrary();
      showToast(replace ? `Trimmed ${res.item.name}` : `Saved ${res.item.name}`);
    } catch (err) {
      showToast(err.message);
      showTrimFrame(state.trimStart);
    } finally {
      $("trimSaveCopyBtn").disabled = false;
      $("trimReplaceBtn").disabled = false;
    }
  }

  // ---------------- Interactive Spotlight Guided Tour ----------------

  function buildTourSteps() {
    if (state.app?.source) {
      return [
        {
          nav: "converter",
          target: "#headerUrlForm",
          title: "Fetch a new link anytime",
          copy: "Paste any X / Twitter, video, or GIF link right here to load a new clip without leaving the editor.",
          tip: "Tip: Press Ctrl+V anywhere in the app to paste a link.",
        },
        {
          nav: "converter",
          target: "#cropBtn",
          title: "Visual Crop & inline Trim",
          copy: "Click Crop to drag a rule-of-thirds frame with aspect-ratio presets, and use the Trim slider right below the preview for videos, GIFs, and animated WebPs.",
          tip: "",
        },
        {
          nav: "converter",
          target: "#scaleRange",
          scroll: true,
          title: "Sticky Resize & Discord limits",
          copy: "Drag Resize — it snaps to 25%, 50%, and 75% (hold Shift for free drag). Use Discord upload limit presets (Free 20 MB, Basic 50 MB, Nitro 1 GB) or turn limits off per clip right above Convert.",
          tip: "",
        },
        {
          nav: "converter",
          target: "#moreOptionsDetails",
          scroll: true,
          title: "Boomerang loop & GIF export",
          copy: "Expand More options for Boomerang (ping-pong) loop, playback speed, reverse, and switching output format between WebP and GIF.",
          tip: "",
        },
        {
          nav: "library",
          target: "#newFolderBtn",
          title: "Your built-in Library",
          copy: "We switched to Library! Hover animated cards to play, organize into folders, click Trim for frame-by-frame cutting, or click Edit to Open in Editor and Save Changes in place.",
          tip: "",
        },
        {
          nav: "library",
          target: "#settingsBtn",
          title: "Settings & 1-click updates",
          copy: "Customize auto-save, hover-to-play, browser cookies for login-gated X posts, theme, and automatic GitHub updates.",
          tip: "Click ? anytime in the top bar to replay this tour.",
        },
      ];
    }

    return [
      {
        nav: "converter",
        target: "#heroUrlForm",
        title: "Paste a link & fetch",
        copy: "Drop in any X / Twitter, Reddit, YouTube, TikTok, Giphy, Tenor, or direct media URL and click Fetch.",
        tip: "Tip: Press Ctrl+V anywhere in the app to paste a link.",
      },
      {
        nav: "converter",
        target: "#landingDropzone",
        title: "Or drop local files",
        copy: "Drag and drop videos, GIFs, WebPs, or multiple PNG/JPG images to build an animated sequence.",
        tip: "",
      },
      {
        nav: "converter",
        target: "#openBtn",
        title: "Open files from anywhere",
        copy: "Click Open anytime to pick files from your PC. Once a clip loads, you unlock Crop, inline Trim, sticky Resize snapping, Boomerang loop, and GIF export.",
        tip: "",
      },
      {
        nav: "library",
        target: "#newFolderBtn",
        title: "Organize in your Library",
        copy: "We switched to Library! Create real folders, hover animated cards to preview them, click Copy for your clipboard, or click Edit to Open in Editor and Save Changes in place.",
        tip: "",
      },
      {
        nav: "library",
        target: "#librarySelectBtn",
        title: "Bulk select & move",
        copy: "Click Select to pick multiple items and move them into a folder (or create a new one) all at once — or drag cards onto folders on the left.",
        tip: "",
      },
      {
        nav: "library",
        target: "#settingsBtn",
        title: "Settings & 1-click updates",
        copy: "Set your default save folder, auto-save, hover-to-play, browser cookies for login-gated X posts, and automatic GitHub updates.",
        tip: "Click ? anytime to replay this tour (try it with a clip open for an editor walkthrough!).",
      },
    ];
  }

  function positionTourStep() {
    if ($("tutorialModal").classList.contains("hidden")) return;
    const step = state.tourSteps[state.tutorialStep];
    const spotlight = $("tourSpotlight");
    const card = $("tourCard");
    if (!step) return;

    const el = step.target ? document.querySelector(step.target) : null;
    if (el && step.scroll) {
      try { el.scrollIntoView({ block: "center", behavior: "instant" }); } catch (_) {}
    }

    const rect = el ? el.getBoundingClientRect() : null;
    const vw = window.innerWidth;
    const vh = window.innerHeight;
    const cardW = card.offsetWidth || 350;
    const cardH = card.offsetHeight || 190;
    const margin = 12;
    const gap = 14;

    if (!rect || rect.width < 2 || rect.height < 2) {
      spotlight.classList.add("hidden");
      card.style.left = `${Math.max(margin, (vw - cardW) / 2)}px`;
      card.style.top = `${Math.max(margin, (vh - cardH) / 2)}px`;
      return;
    }

    const pad = 6;
    const sLeft = Math.max(4, rect.left - pad);
    const sTop = Math.max(4, rect.top - pad);
    const sRight = Math.min(vw - 4, rect.right + pad);
    const sBottom = Math.min(vh - 4, rect.bottom + pad);
    const sW = Math.max(24, sRight - sLeft);
    const sH = Math.max(24, sBottom - sTop);

    spotlight.style.left = `${sLeft}px`;
    spotlight.style.top = `${sTop}px`;
    spotlight.style.width = `${sW}px`;
    spotlight.style.height = `${sH}px`;
    spotlight.classList.remove("hidden");

    // Pick best non-overlapping placement: below -> above -> left -> right -> clamped center
    let left = sLeft;
    let top = sBottom + gap;

    if (sBottom + gap + cardH <= vh - margin) {
      top = sBottom + gap;
      left = sLeft + (sW - cardW) / 2;
    } else if (sTop - gap - cardH >= margin) {
      top = sTop - gap - cardH;
      left = sLeft + (sW - cardW) / 2;
    } else if (sLeft - gap - cardW >= margin) {
      left = sLeft - gap - cardW;
      top = sTop + (sH - cardH) / 2;
    } else if (sRight + gap + cardW <= vw - margin) {
      left = sRight + gap;
      top = sTop + (sH - cardH) / 2;
    } else {
      left = (vw - cardW) / 2;
      top = vh - cardH - margin;
    }

    left = Math.max(margin, Math.min(vw - cardW - margin, left));
    top = Math.max(margin, Math.min(vh - cardH - margin, top));
    card.style.left = `${left}px`;
    card.style.top = `${top}px`;
  }

  function renderTutorialStep() {
    const steps = state.tourSteps;
    if (!steps.length) return;
    const idx = Math.max(0, Math.min(steps.length - 1, state.tutorialStep));
    state.tutorialStep = idx;
    const step = steps[idx];

    const switched = Boolean(step.nav && state.activeNav !== step.nav);
    if (switched) {
      switchNav(step.nav);
    }

    $("tourStepBadge").textContent = `Step ${idx + 1} of ${steps.length}`;
    $("tutorialTitle").textContent = step.title;
    $("tourCopy").textContent = step.copy;
    const tipEl = $("tourTip");
    if (step.tip) {
      tipEl.textContent = step.tip;
      tipEl.classList.remove("hidden");
    } else {
      tipEl.classList.add("hidden");
    }

    const dotsWrap = $("tutorialDots");
    dotsWrap.innerHTML = "";
    steps.forEach((_, i) => {
      const dot = document.createElement("span");
      dot.className = `tut-dot${i === idx ? " active" : ""}`;
      dotsWrap.appendChild(dot);
    });

    $("tutorialBackBtn").classList.toggle("hidden", idx === 0);
    $("tutorialNextBtn").textContent = idx >= steps.length - 1 ? "Done" : "Next";

    clearTimeout(state.tourRepositionTimer);
    requestAnimationFrame(() => positionTourStep());
    if (switched) {
      state.tourRepositionTimer = setTimeout(() => positionTourStep(), 90);
    }
  }

  function openTutorialModal() {
    state.tourReturnNav = state.activeNav;
    state.tourSteps = buildTourSteps();
    state.tutorialStep = 0;
    $("tutorialModal").classList.remove("hidden");
    renderTutorialStep();
  }

  function compareSemver(a, b) {
    const parse = (v) =>
      String(v || "0")
        .trim()
        .replace(/^v/i, "")
        .split(/[-+]/)[0]
        .split(".")
        .map((n) => parseInt(n, 10) || 0);
    const pa = parse(a);
    const pb = parse(b);
    const len = Math.max(pa.length, pb.length);
    for (let i = 0; i < len; i += 1) {
      const da = pa[i] || 0;
      const db = pb[i] || 0;
      if (da !== db) return da > db ? 1 : -1;
    }
    return 0;
  }

  function cleanMdText(str) {
    return String(str || "").replace(/\*\*/g, "").replace(/`/g, "");
  }

  function openWhatsNewModal() {
    const log = state.app?.changelog;
    const ver = log?.version || state.app?.version || "1.0.0";
    $("whatsNewVersionPill").textContent = `v${ver}`;
    const container = $("whatsNewContent");
    container.innerHTML = "";

    const sections = log?.sections || [];
    if (!sections.length) {
      const empty = document.createElement("p");
      empty.className = "whats-new-empty";
      empty.textContent = `You're running EzWEBP v${ver}.`;
      container.appendChild(empty);
    } else {
      sections.forEach((sec) => {
        const secEl = document.createElement("div");
        secEl.className = "whats-new-section";

        const heading = document.createElement("h3");
        heading.className = "whats-new-heading";
        heading.textContent = sec.heading || "Changes";
        secEl.appendChild(heading);

        const ul = document.createElement("ul");
        ul.className = "whats-new-list";
        (sec.items || []).forEach((item) => {
          const li = document.createElement("li");
          if (item.title) {
            const strong = document.createElement("strong");
            strong.className = "whats-new-item-title";
            strong.textContent = `${cleanMdText(item.title)}: `;
            li.appendChild(strong);
          }
          li.appendChild(document.createTextNode(cleanMdText(item.text)));
          ul.appendChild(li);
        });
        secEl.appendChild(ul);
        container.appendChild(secEl);
      });
    }

    $("whatsNewModal").classList.remove("hidden");
  }

  async function closeWhatsNewModal(persist = true) {
    $("whatsNewModal").classList.add("hidden");
    const ver = state.app?.version || "";
    if (persist && ver && state.app?.settings?.last_seen_version !== ver) {
      await patchSettings({ last_seen_version: ver });
    }
    if (state.pendingUpdateModal) {
      state.pendingUpdateModal = false;
      openUpdateModal();
    }
  }

  async function closeTutorialModal(persist = true) {
    clearTimeout(state.tourRepositionTimer);
    $("tutorialModal").classList.add("hidden");
    $("tourSpotlight").classList.add("hidden");
    if (state.tourReturnNav && state.activeNav !== state.tourReturnNav) {
      switchNav(state.tourReturnNav);
    }
    state.tourReturnNav = null;
    if (persist && state.app?.settings && !state.app.settings.has_seen_tutorial) {
      await patchSettings({ has_seen_tutorial: true });
    }
    if (state.pendingUpdateModal) {
      state.pendingUpdateModal = false;
      openUpdateModal();
    }
  }

  function openLightbox(item) {
    state.lightboxItem = item;
    $("lightboxTitle").textContent = item.name;
    $("lightboxStats").textContent = formatStats(item);
    $("lightboxImage").src = `/media/library/${encodeRelPath(item.rel_path)}?t=${Date.now()}`;
    $("lightboxRenameInput").value = item.stem;
    $("lightboxFavBtn").classList.toggle("active", Boolean(item.favorite));
    $("lightboxFavBtn").setAttribute("aria-pressed", String(Boolean(item.favorite)));
    $("lightboxFavBtn").textContent = item.favorite ? "★" : "☆";
    const folderNames = (state.libData?.folders || []).map((f) => f.name);
    populateFolderSelect($("lightboxMoveSelect"), folderNames, item.folder || "");
    $("lightboxTrimBtn").classList.toggle("hidden", (item.frame_count || 1) <= 1);
    $("lightboxRevealBtn").textContent = hasBridge() ? "Show in Folder" : "Download";
    $("lightboxModal").classList.remove("hidden");
  }

  function closeLightbox() {
    $("lightboxModal").classList.add("hidden");
    $("lightboxImage").src = "";
    state.lightboxItem = null;
  }

  async function openLibraryItemInConverter(relPath) {
    try {
      const updated = await apiFetch("/api/library/items/open", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ rel_path: relPath }),
      });
      closeLightbox();
      state.viewMode = "source";
      switchNav("converter");
      renderApp(updated);
      showToast("Loaded into Editor");
    } catch (err) {
      showToast(err.message);
    }
  }

  async function deleteLibraryItem(relPath) {
    try {
      if (state.lightboxItem?.rel_path === relPath) {
        closeLightbox();
      }
      const res = await apiFetch("/api/library/items/delete", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ rel_path: relPath }),
      });
      if (res.state) {
        state.app = res.state;
        syncSettingsUI(res.state);
      }
      loadLibrary();
      showToast("Deleted from Library");
    } catch (err) {
      showToast(err.message);
    }
  }

  function openDeleteFolderModal(folder) {
    state.pendingDeleteFolder = folder.name;
    $("deleteFolderTitle").textContent = `Delete "${folder.name}"?`;
    $("deleteFolderCopy").textContent = folder.count > 0
      ? `This folder contains ${folder.count} saved WebP${folder.count === 1 ? "" : "s"}. Choose what to do with them.`
      : "This folder is empty.";
    $("deleteFolderModal").classList.remove("hidden");
  }

  function closeDeleteFolderModal() {
    $("deleteFolderModal").classList.add("hidden");
    state.pendingDeleteFolder = null;
  }

  async function confirmDeleteFolder(keepFiles) {
    const name = state.pendingDeleteFolder;
    if (!name) return;
    closeDeleteFolderModal();
    try {
      const res = await apiFetch("/api/library/folders/delete", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ name, keep_files: keepFiles }),
      });
      if (state.libFolder === name) state.libFolder = "__all__";
      if (res.state) {
        state.app = res.state;
        syncSettingsUI(res.state);
      }
      loadLibrary();
      showToast(keepFiles ? "Folder removed (WebPs kept in Unsorted)" : "Folder deleted");
    } catch (err) {
      showToast(err.message);
    }
  }

  function openUpdateModal() {
    const info = state.updateInfo;
    if (!info || !info.update_available) {
      openSettingsModal();
      return;
    }
    $("updateModalVersions").textContent = `v${info.current_version} → v${info.latest_version}`;
    $("updateModalMessage").textContent = info.message || `Version v${info.latest_version} is available on GitHub.`;
    const notesEl = $("updateModalNotes");
    if (info.notes) {
      notesEl.textContent = info.notes;
      notesEl.classList.remove("hidden");
    } else {
      notesEl.classList.add("hidden");
    }
    $("updateModalProgress").classList.add("hidden");
    const canInAppUpdate = Boolean(info.can_self_update || info.can_git_update);
    $("updateModalApplyBtn").textContent = canInAppUpdate ? "Update now" : "Download update";
    $("updateModalApplyBtn").disabled = false;
    $("updateModalApplyBtn").classList.remove("hidden");
    $("updateModal").classList.remove("hidden");
  }

  function closeUpdateModal() {
    $("updateModal").classList.add("hidden");
  }

  async function handleCheckUpdates(silent = false, promptOnStartup = false) {
    if (state.updateBusy) return;
    const checkBtn = $("checkUpdatesBtn");
    const statusEl = $("updateStatusText");
    const applyBtn = $("applyUpdateBtn");
    const pill = $("updateNoticePill");

    if (!silent) {
      checkBtn.disabled = true;
      statusEl.textContent = "Checking GitHub for updates...";
      statusEl.classList.remove("available");
    }

    try {
      const info = await apiFetch("/api/update/check");
      state.updateInfo = info;
      if (info.update_available) {
        pill.textContent = `Update v${info.latest_version}`;
        pill.classList.remove("hidden");
        statusEl.textContent = info.message;
        statusEl.classList.add("available");
        const canInAppUpdate = Boolean(info.can_self_update || info.can_git_update);
        applyBtn.textContent = canInAppUpdate ? "Update now" : "Download update";
        applyBtn.classList.remove("hidden");

        const skipped = (state.app?.settings?.skipped_update_version || "").trim();
        if (promptOnStartup && info.latest_version !== skipped) {
          const modalOpen =
            !$("discordTierModal").classList.contains("hidden") ||
            !$("tutorialModal").classList.contains("hidden") ||
            !$("whatsNewModal").classList.contains("hidden");
          if (modalOpen) {
            state.pendingUpdateModal = true;
          } else {
            openUpdateModal();
          }
        }
      } else {
        pill.classList.add("hidden");
        applyBtn.classList.add("hidden");
        if (!silent) {
          statusEl.textContent = info.message || "You're up to date.";
          statusEl.classList.remove("available");
        }
      }
    } catch (err) {
      if (!silent) {
        statusEl.textContent = `Could not check for updates: ${err.message}`;
        statusEl.classList.remove("available");
      }
    } finally {
      if (!silent) {
        checkBtn.disabled = false;
      }
    }
  }

  async function handleApplyUpdate() {
    const info = state.updateInfo;
    if (!info || state.updateBusy) return;

    const canInAppUpdate = Boolean(info.can_self_update || info.can_git_update);
    if (!canInAppUpdate) {
      const url = info.download_url || info.release_url;
      if (!url) return;
      try {
        await apiFetch("/api/open-external", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ url }),
        });
      } catch (err) {
        showToast(err.message);
      }
      return;
    }

    state.updateBusy = true;
    const applyBtn = $("applyUpdateBtn");
    const checkBtn = $("checkUpdatesBtn");
    const statusEl = $("updateStatusText");
    const mApplyBtn = $("updateModalApplyBtn");
    const mProgress = $("updateModalProgress");
    const mFill = $("updateModalProgressFill");
    const mStatus = $("updateModalStatus");

    applyBtn.disabled = true;
    checkBtn.disabled = true;
    mApplyBtn.disabled = true;
    statusEl.textContent = "Starting update...";
    if (!$("updateModal").classList.contains("hidden")) {
      mProgress.classList.remove("hidden");
      mFill.style.width = "10%";
      mStatus.textContent = "Starting update...";
    }

    try {
      const { job_id } = await apiFetch("/api/update/apply", { method: "POST" });
      const res = await pollJob(job_id, (pct, msg) => {
        const text = msg || `Updating... ${Math.round(pct)}%`;
        statusEl.textContent = text;
        mFill.style.width = `${Math.max(10, Math.min(100, pct))}%`;
        mStatus.textContent = text;
      });
      const doneMsg = res.will_restart
        ? "Update ready! Restarting EzWEBP..."
        : (res.message || "Updated! Restart EzWEBP to finish.");
      statusEl.textContent = doneMsg;
      statusEl.classList.add("available");
      applyBtn.classList.add("hidden");
      $("updateNoticePill").classList.add("hidden");
      mStatus.textContent = doneMsg;
      mApplyBtn.classList.add("hidden");
      showToast(res.will_restart ? "Update ready! Restarting EzWEBP..." : "Updated! Close and reopen EzWEBP to finish.");
    } catch (err) {
      statusEl.textContent = err.message;
      statusEl.classList.remove("available");
      mStatus.textContent = err.message;
      showToast(`Update failed: ${err.message}`);
    } finally {
      state.updateBusy = false;
      applyBtn.disabled = false;
      checkBtn.disabled = false;
      mApplyBtn.disabled = false;
    }
  }

  function openSettingsModal() {
    if (state.app) syncSettingsUI(state.app);
    $("settingsModal").classList.remove("hidden");
  }

  function closeSettingsModal() {
    $("settingsModal").classList.add("hidden");
  }

  // ---------------- Event Wiring ----------------

  function wireEvents() {
    // Custom frameless desktop toolbar controls
    const winMinBtn = $("winMinBtn");
    const winMaxBtn = $("winMaxBtn");
    const winCloseBtn = $("winCloseBtn");
    const appTopbar = $("appTopbar");

    if (winMinBtn) {
      winMinBtn.addEventListener("click", () => {
        if (hasBridge() && typeof window.pywebview.api.window_minimize === "function") {
          window.pywebview.api.window_minimize();
        }
      });
    }
    if (winMaxBtn) {
      winMaxBtn.addEventListener("click", async () => {
        if (hasBridge() && typeof window.pywebview.api.window_toggle_maximize === "function") {
          const isMax = await window.pywebview.api.window_toggle_maximize();
          setWindowMaximized(isMax);
        }
      });
    }
    if (winCloseBtn) {
      winCloseBtn.addEventListener("click", () => {
        if (hasBridge() && typeof window.pywebview.api.window_close === "function") {
          window.pywebview.api.window_close();
        }
      });
    }

    if (appTopbar) {
      const isInteractiveTarget = (el) =>
        Boolean(el && el.closest("button, input, a, select, textarea, .no-drag"));

      appTopbar.addEventListener("pointerdown", (e) => {
        if (e.button !== 0 || !document.body.classList.contains("desktop-mode")) return;
        if (isInteractiveTarget(e.target)) return;
        const startX = e.screenX;
        const startY = e.screenY;
        let dragging = false;

        const cleanup = () => {
          window.removeEventListener("pointermove", onMove);
          window.removeEventListener("pointerup", cleanup);
          window.removeEventListener("pointercancel", cleanup);
          window.removeEventListener("blur", cleanup);
        };

        const onMove = (ev) => {
          if (dragging) return;
          if (Math.hypot(ev.screenX - startX, ev.screenY - startY) >= 4) {
            dragging = true;
            cleanup();
            if (document.body.classList.contains("window-maximized")) {
              setWindowMaximized(false);
            }
            if (hasBridge() && typeof window.pywebview.api.start_window_drag === "function") {
              window.pywebview.api.start_window_drag();
            }
          }
        };

        window.addEventListener("pointermove", onMove);
        window.addEventListener("pointerup", cleanup);
        window.addEventListener("pointercancel", cleanup);
        window.addEventListener("blur", cleanup);
      });

      appTopbar.addEventListener("dblclick", async (e) => {
        if (!document.body.classList.contains("desktop-mode")) return;
        if (isInteractiveTarget(e.target)) return;
        if (hasBridge() && typeof window.pywebview.api.window_toggle_maximize === "function") {
          const isMax = await window.pywebview.api.window_toggle_maximize();
          setWindowMaximized(isMax);
        }
      });
    }

    document.querySelectorAll(".win-resize-handle").forEach((handle) => {
      handle.addEventListener("pointerdown", (e) => {
        if (
          e.button !== 0 ||
          !document.body.classList.contains("desktop-mode") ||
          document.body.classList.contains("window-maximized")
        ) {
          return;
        }
        e.preventDefault();
        const edge = handle.dataset.resize;
        if (!edge || !hasBridge() || typeof window.pywebview.api.start_window_resize !== "function") {
          return;
        }

        const pointerId = e.pointerId;
        try {
          handle.setPointerCapture(pointerId);
        } catch (_err) {
          // Ignore if unsupported
        }
        document.documentElement.classList.add("window-resizing");
        document.documentElement.style.cursor = getComputedStyle(handle).cursor;

        const cleanup = () => {
          document.documentElement.classList.remove("window-resizing");
          document.documentElement.style.cursor = "";
          handle.removeEventListener("pointerup", cleanup);
          handle.removeEventListener("pointercancel", cleanup);
          handle.removeEventListener("lostpointercapture", cleanup);
          window.removeEventListener("pointerup", cleanup);
          window.removeEventListener("blur", cleanup);
          try {
            if (handle.hasPointerCapture && handle.hasPointerCapture(pointerId)) {
              handle.releasePointerCapture(pointerId);
            }
          } catch (_err) {
            // Already released
          }
        };

        handle.addEventListener("pointerup", cleanup);
        handle.addEventListener("pointercancel", cleanup);
        handle.addEventListener("lostpointercapture", cleanup);
        window.addEventListener("pointerup", cleanup);
        window.addEventListener("blur", cleanup);
        window.pywebview.api.start_window_resize(edge);
      });
    });

    if (hasBridge()) {
      enableDesktopChrome();
    }

    let maxSyncTimer = null;
    window.addEventListener("resize", () => {
      if (!document.body.classList.contains("desktop-mode")) return;
      clearTimeout(maxSyncTimer);
      maxSyncTimer = setTimeout(async () => {
        if (hasBridge() && typeof window.pywebview.api.window_is_maximized === "function") {
          try {
            const isMax = await window.pywebview.api.window_is_maximized();
            setWindowMaximized(isMax);
          } catch (_err) {
            // Non-fatal
          }
        }
      }, 90);
    });

    // Topbar navigation
    $("navConverterBtn").addEventListener("click", () => switchNav("converter"));
    $("navLibraryBtn").addEventListener("click", () => switchNav("library"));
    $("navEmoteBtn").addEventListener("click", () => switchNav("emote"));

    // URL forms
    $("heroUrlForm").addEventListener("submit", (e) => {
      e.preventDefault();
      handleFetchUrl($("heroUrlInput").value, false);
    });
    $("headerUrlForm").addEventListener("submit", (e) => {
      e.preventDefault();
      handleFetchUrl($("headerUrlInput").value, true);
    });

    // File open & dropzone
    $("openBtn").addEventListener("click", () => {
      if (state.activeNav === "emote") handleEmoteOpenFile();
      else handleOpenFiles();
    });
    $("sendToEmoteBtn").addEventListener("click", handleSendConverterToEmote);
    $("landingDropzone").addEventListener("click", handleOpenFiles);
    $("addFramesBtn").addEventListener("click", handleAddFrames);
    $("fileInput").addEventListener("change", (e) => uploadFiles(e.target.files, false));
    $("addFramesInput").addEventListener("change", (e) => uploadFiles(e.target.files, true));

    // Settings modal & Help tutorial
    $("helpBtn").addEventListener("click", openTutorialModal);
    $("tutorialSkipBtn").addEventListener("click", () => closeTutorialModal(true));
    $("tourBackdrop").addEventListener("click", () => closeTutorialModal(true));
    $("tutorialBackBtn").addEventListener("click", () => {
      if (state.tutorialStep > 0) {
        state.tutorialStep -= 1;
        renderTutorialStep();
      }
    });
    $("tutorialNextBtn").addEventListener("click", () => {
      if (state.tutorialStep >= state.tourSteps.length - 1) {
        closeTutorialModal(true);
      } else {
        state.tutorialStep += 1;
        renderTutorialStep();
      }
    });

    $("settingsBtn").addEventListener("click", openSettingsModal);
    $("updateNoticePill").addEventListener("click", openUpdateModal);
    $("checkUpdatesBtn").addEventListener("click", () => handleCheckUpdates(false, false));
    $("applyUpdateBtn").addEventListener("click", handleApplyUpdate);
    $("closeUpdateModalBtn").addEventListener("click", closeUpdateModal);
    $("updateModalLaterBtn").addEventListener("click", closeUpdateModal);
    $("updateModal").addEventListener("click", (e) => {
      if (e.target === $("updateModal")) closeUpdateModal();
    });
    $("updateModalApplyBtn").addEventListener("click", handleApplyUpdate);
    $("updateModalSkipBtn").addEventListener("click", async () => {
      const ver = state.updateInfo?.latest_version || "";
      if (ver) {
        await patchSettings({ skipped_update_version: ver });
      }
      closeUpdateModal();
      showToast(`Skipped update v${ver}`);
    });
    $("checkUpdatesStartupToggle").addEventListener("change", (e) => {
      patchSettings({ check_updates_on_startup: e.target.checked });
    });
    $("libraryHoverPlayToggle").addEventListener("change", async (e) => {
      await patchSettings({ library_hover_play: e.target.checked });
      if (state.activeNav === "library") loadLibrary();
    });
    $("closeSettingsBtn").addEventListener("click", closeSettingsModal);
    $("settingsModal").addEventListener("click", (e) => {
      if (e.target === $("settingsModal")) closeSettingsModal();
    });

    $("settingsDiscordTierSeg").addEventListener("click", async (e) => {
      const btn = e.target.closest(".seg-btn");
      if (!btn) return;
      const tier = btn.dataset.tier || "none";
      await patchSettings({ discord_tier: tier, has_chosen_discord_tier: true });
      if (!$("targetToggle").checked) {
        state.activeDiscordTier = tier;
        renderLimitUI();
        markDirty(false);
      }
    });
    $("defaultSaveTargetSeg").addEventListener("click", (e) => {
      const btn = e.target.closest(".seg-btn");
      if (!btn) return;
      patchSettings({ default_save_target: btn.dataset.target });
    });
    $("defaultLibFolderSelect").addEventListener("change", (e) => {
      patchSettings({ default_library_folder: e.target.value });
    });
    $("autoSaveToggle").addEventListener("change", (e) => {
      patchSettings({ auto_save_on_convert: e.target.checked });
    });
    $("autoCopyToggle").addEventListener("change", (e) => {
      patchSettings({ auto_copy_on_convert: e.target.checked });
    });
    $("filenameModeSelect").addEventListener("change", (e) => {
      patchSettings({ filename_mode: e.target.value });
    });
    $("filenamePrefixInput").addEventListener("change", (e) => {
      patchSettings({ filename_prefix: e.target.value });
    });
    $("cookiesSelect").addEventListener("change", (e) => {
      patchSettings({ cookies_browser: e.target.value });
    });
    $("settingsThemeSeg").addEventListener("click", (e) => {
      const btn = e.target.closest(".seg-btn");
      if (!btn) return;
      patchSettings({ theme: btn.dataset.theme });
    });
    $("settingsReplayTutBtn").addEventListener("click", () => {
      closeSettingsModal();
      openTutorialModal();
    });
    $("settingsVersionBadge").addEventListener("click", () => {
      closeSettingsModal();
      openWhatsNewModal();
    });
    $("closeWhatsNewBtn").addEventListener("click", () => closeWhatsNewModal(true));
    $("whatsNewOkBtn").addEventListener("click", () => closeWhatsNewModal(true));
    $("whatsNewModal").addEventListener("click", (e) => {
      if (e.target === $("whatsNewModal")) closeWhatsNewModal(true);
    });
    $("whatsNewTourBtn").addEventListener("click", async () => {
      await closeWhatsNewModal(true);
      openTutorialModal();
    });
    $("chooseFolderBtn").addEventListener("click", async () => {
      if (!hasBridge()) {
        showToast("Folder picker is available in desktop mode.");
        return;
      }
      try {
        const folder = await window.pywebview.api.choose_save_folder();
        if (folder) {
          const refreshed = await apiFetch("/api/state");
          renderApp(refreshed);
          showToast("Custom save folder updated");
        }
      } catch (err) {
        showToast(err?.message || "Could not open folder picker.");
      }
    });
    $("chooseLibraryDirBtn").addEventListener("click", async () => {
      if (!hasBridge()) {
        showToast("Folder picker is available in desktop mode.");
        return;
      }
      try {
        const folder = await window.pywebview.api.choose_library_folder();
        if (folder) {
          const refreshed = await apiFetch("/api/state");
          renderApp(refreshed);
          if (state.activeNav === "library") loadLibrary();
          showToast("Library folder updated");
        }
      } catch (err) {
        showToast(err?.message || "Could not open folder picker.");
      }
    });

    // Theme toggle (tap = Light/Dark, hold 550ms = Pure Black OLED eclipse)
    const themeBtnEl = $("themeBtn");
    const cancelThemeHold = () => {
      clearTimeout(state.themeHoldTimer);
      state.themeHoldTimer = null;
      themeBtnEl.classList.remove("charging");
    };
    themeBtnEl.addEventListener("pointerdown", (e) => {
      if (e.button !== 0 && e.pointerType === "mouse") return;
      state.themeHoldTriggered = false;
      themeBtnEl.classList.add("charging");
      state.themeHoldTimer = setTimeout(() => {
        state.themeHoldTriggered = true;
        themeBtnEl.classList.remove("charging");
        const current = document.documentElement.getAttribute("data-theme") || "dark";
        const next = current === "oled" ? "dark" : "oled";
        triggerThemeEclipse(next, themeBtnEl);
      }, 550);
    });
    themeBtnEl.addEventListener("pointerup", () => {
      const wasHold = state.themeHoldTriggered;
      cancelThemeHold();
      if (wasHold) return;
      const current = document.documentElement.getAttribute("data-theme") || "dark";
      const next = current === "oled" ? "dark" : (current === "light" ? "dark" : "light");
      patchSettings({ theme: next });
    });
    themeBtnEl.addEventListener("pointerleave", cancelThemeHold);
    themeBtnEl.addEventListener("pointercancel", cancelThemeHold);

    // Stage controls
    $("tabSource").addEventListener("click", () => {
      state.viewMode = "source";
      renderApp(state.app);
    });
    $("tabOutput").addEventListener("click", () => {
      if (!state.app?.output) return;
      if (state.cropMode) setCropMode(false);
      state.viewMode = "output";
      renderApp(state.app);
    });

    // Visual Crop, Add to Library & Save Original controls
    $("addSourceToLibBtn").addEventListener("click", handleAddSourceToLibrary);
    $("downloadSourceBtn").addEventListener("click", handleSaveOriginal);
    $("cropBtn").addEventListener("click", () => setCropMode(!state.cropMode));
    $("cropDoneBtn").addEventListener("click", () => setCropMode(false));
    $("cropResetBtn").addEventListener("click", () => resetCrop(false));
    $("cropRatioPills").addEventListener("click", (e) => {
      const pill = e.target.closest(".pill");
      if (!pill) return;
      applyCropAspectRatio(pill.dataset.ratio || "");
    });

    const syncCropFromInputs = () => {
      const src = state.app?.source;
      if (!src) return;
      const next = normalizeCropRect({
        x: parseInt($("cropXInput").value, 10) || 0,
        y: parseInt($("cropYInput").value, 10) || 0,
        w: parseInt($("cropWInput").value, 10) || src.width,
        h: parseInt($("cropHInput").value, 10) || src.height,
      }, src);
      state.crop = next;
      if (state.cropRatio && Math.abs((next.w / next.h) - state.cropRatio) > 0.03) {
        state.cropRatio = null;
        setActivePill($("cropRatioPills"), (b) => b.dataset.ratio === "");
      }
      renderCropBox();
      updateCropIndicator();
      updateEffectiveDimUI();
      markDirty(false);
    };
    ["cropXInput", "cropYInput", "cropWInput", "cropHInput"].forEach((id) => {
      $(id).addEventListener("change", syncCropFromInputs);
    });

    const cropBoxEl = $("cropBox");
    cropBoxEl.addEventListener("pointerdown", (e) => {
      const src = state.app?.source;
      const rect = state.cropOverlayRect;
      if (!src || !rect || !state.cropMode) return;
      e.preventDefault();
      e.stopPropagation();
      const handle = e.target.closest("[data-handle]")?.dataset.handle || "move";
      const cur = state.crop || { x: 0, y: 0, w: src.width, h: src.height };
      state.cropDrag = {
        handle,
        startX: e.clientX,
        startY: e.clientY,
        orig: { ...cur },
      };
      cropBoxEl.setPointerCapture(e.pointerId);
    });

    cropBoxEl.addEventListener("pointermove", (e) => {
      const drag = state.cropDrag;
      const src = state.app?.source;
      const rect = state.cropOverlayRect;
      if (!drag || !src || !rect) return;
      e.preventDefault();
      const dx = ((e.clientX - drag.startX) / rect.width) * src.width;
      const dy = ((e.clientY - drag.startY) / rect.height) * src.height;
      const o = drag.orig;
      const minW = Math.min(16, src.width);
      const minH = Math.min(16, src.height);
      const h = drag.handle;

      if (h === "move") {
        state.crop = normalizeCropRect({ x: o.x + dx, y: o.y + dy, w: o.w, h: o.h }, src);
      } else {
        let left = o.x;
        let top = o.y;
        let right = o.x + o.w;
        let bottom = o.y + o.h;

        if (h.includes("w")) left = Math.max(0, Math.min(right - minW, o.x + dx));
        if (h.includes("e")) right = Math.min(src.width, Math.max(left + minW, o.x + o.w + dx));
        if (h.includes("n")) top = Math.max(0, Math.min(bottom - minH, o.y + dy));
        if (h.includes("s")) bottom = Math.min(src.height, Math.max(top + minH, o.y + o.h + dy));

        let nw = right - left;
        let nh = bottom - top;
        const ratio = state.cropRatio;

        if (ratio) {
          if (h === "n" || h === "s") {
            const cx = (left + right) / 2;
            nw = nh * ratio;
            if (nw > src.width) {
              nw = src.width;
              nh = nw / ratio;
            }
            if (nw < minW) {
              nw = minW;
              nh = nw / ratio;
            }
            left = Math.max(0, Math.min(src.width - nw, cx - nw / 2));
            right = left + nw;
            if (h === "n") top = bottom - nh;
            else bottom = top + nh;
          } else if (h === "e" || h === "w") {
            const cy = (top + bottom) / 2;
            nh = nw / ratio;
            if (nh > src.height) {
              nh = src.height;
              nw = nh * ratio;
            }
            if (nh < minH) {
              nh = minH;
              nw = nh * ratio;
            }
            top = Math.max(0, Math.min(src.height - nh, cy - nh / 2));
            bottom = top + nh;
            if (h === "w") left = right - nw;
            else right = left + nw;
          } else {
            // Corner handles: derive height from width, clamp to anchor side
            nh = nw / ratio;
            const maxH = h.includes("n") ? bottom : (src.height - top);
            if (nh > maxH) {
              nh = maxH;
              nw = nh * ratio;
            }
            const maxW = h.includes("w") ? right : (src.width - left);
            if (nw > maxW) {
              nw = maxW;
              nh = nw / ratio;
            }
            if (nw < minW) {
              nw = minW;
              nh = nw / ratio;
            }
            if (nh < minH) {
              nh = minH;
              nw = nh * ratio;
            }
            if (h.includes("w")) left = right - nw;
            else right = left + nw;
            if (h.includes("n")) top = bottom - nh;
            else bottom = top + nh;
          }
        }

        state.crop = normalizeCropRect({ x: left, y: top, w: right - left, h: bottom - top }, src);
      }

      renderCropBox();
      updateCropIndicator();
      updateEffectiveDimUI();
      markDirty(false);
    });

    const endCropDrag = (e) => {
      if (!state.cropDrag) return;
      state.cropDrag = null;
      try { cropBoxEl.releasePointerCapture(e.pointerId); } catch (_) {}
    };
    cropBoxEl.addEventListener("pointerup", endCropDrag);
    cropBoxEl.addEventListener("pointercancel", endCropDrag);

    window.addEventListener("resize", () => {
      if (state.cropMode) syncCropOverlayBounds();
      if (state.activeNav === "emote" && state.emote.data?.source) {
        if (state.emote.cropMode) syncEmoteCropOverlayBounds();
        else renderEmoteView();
      }
      if (!$("tutorialModal").classList.contains("hidden")) positionTourStep();
    });
    $("previewVideo").addEventListener("loadedmetadata", () => {
      if (state.cropMode) syncCropOverlayBounds();
    });
    $("previewImage").addEventListener("load", () => {
      if (state.cropMode) syncCropOverlayBounds();
    });
    if (typeof ResizeObserver !== "undefined") {
      const ro = new ResizeObserver(() => {
        if (state.cropMode) syncCropOverlayBounds();
      });
      ro.observe($("previewCanvas"));
    }

    $("checkerBtn").addEventListener("click", (e) => {
      const btn = e.currentTarget;
      const active = btn.getAttribute("aria-pressed") === "true";
      btn.setAttribute("aria-pressed", String(!active));
      $("previewCanvas").classList.toggle("checker", !active);
    });

    $("clearBtn").addEventListener("click", async () => {
      const data = await apiFetch("/api/clear", { method: "POST" });
      $("heroUrlInput").value = "";
      $("headerUrlInput").value = "";
      hideDownloadStatus(false);
      hideDownloadStatus(true);
      renderApp(data);
    });

    // Preset pills
    $("presetPills").addEventListener("click", (e) => {
      const pill = e.target.closest(".pill");
      if (!pill) return;
      applyPreset(pill.dataset.preset);
    });

    // Resize controls (sticky snap at 25%, 50%, 75%; hold Shift for free drag)
    const SCALE_SNAP_POINTS = [25, 50, 75];
    const SCALE_SNAP_RADIUS = 3;
    $("scaleRange").addEventListener("input", (e) => {
      let pct = parseInt(e.target.value, 10) || 100;
      if (!state.shiftDown) {
        const snap = SCALE_SNAP_POINTS.find((pt) => Math.abs(pct - pt) <= SCALE_SNAP_RADIUS);
        if (snap !== undefined) {
          pct = snap;
          e.target.value = String(pct);
        }
      }
      const dims = getEffectiveSourceDims();
      if (pct >= 100) {
        $("widthInput").value = "";
        $("heightInput").value = "";
        setActivePill($("widthPills"), (b) => b.dataset.width === "");
        $("scaleMeta").textContent = "100%";
      } else if (dims) {
        const w = Math.max(16, Math.round((dims.width * pct) / 100));
        const h = Math.max(16, Math.round((dims.height * pct) / 100));
        $("widthInput").value = String(w);
        $("heightInput").value = String(h);
        setActivePill($("widthPills"), (b) => b.dataset.width === String(w));
        $("scaleMeta").textContent = `${pct}%`;
      }
      markDirty(true);
    });

    $("widthPills").addEventListener("click", (e) => {
      const pill = e.target.closest(".pill");
      if (!pill) return;
      const w = pill.dataset.width;
      $("widthInput").value = w;
      if (!w) {
        $("heightInput").value = "";
      } else if (state.keepAspect && getEffectiveSourceDims()) {
        const dims = getEffectiveSourceDims();
        $("heightInput").value = String(Math.max(16, Math.round((parseInt(w, 10) * dims.height) / dims.width)));
      }
      setActivePill($("widthPills"), (b) => b === pill);
      updateScaleMeta();
      markDirty(true);
    });

    $("widthInput").addEventListener("input", () => {
      const val = parseInt($("widthInput").value, 10);
      setActivePill($("widthPills"), (b) => b.dataset.width === ($("widthInput").value.trim() || ""));
      if (state.keepAspect && val > 0 && getEffectiveSourceDims()) {
        const dims = getEffectiveSourceDims();
        $("heightInput").value = String(Math.max(16, Math.round((val * dims.height) / dims.width)));
      } else if (!$("widthInput").value.trim() && state.keepAspect) {
        $("heightInput").value = "";
      }
      updateScaleMeta();
      markDirty(true);
    });

    $("heightInput").addEventListener("input", () => {
      const val = parseInt($("heightInput").value, 10);
      if (state.keepAspect && val > 0 && getEffectiveSourceDims()) {
        const dims = getEffectiveSourceDims();
        const w = Math.max(16, Math.round((val * dims.width) / dims.height));
        $("widthInput").value = String(w);
        setActivePill($("widthPills"), (b) => b.dataset.width === String(w));
      } else if (!$("heightInput").value.trim() && state.keepAspect) {
        $("widthInput").value = "";
        setActivePill($("widthPills"), (b) => b.dataset.width === "");
      }
      updateScaleMeta();
      markDirty(true);
    });

    $("aspectLockBtn").addEventListener("click", (e) => {
      state.keepAspect = !state.keepAspect;
      e.currentTarget.classList.toggle("active", state.keepAspect);
      e.currentTarget.setAttribute("aria-pressed", String(state.keepAspect));
      updateFitModeVisibility();
      markDirty(false);
    });

    $("fitModeSeg").addEventListener("click", (e) => {
      const btn = e.target.closest(".seg-btn");
      if (!btn) return;
      state.fitMode = btn.dataset.fit;
      setActiveSeg($("fitModeSeg"), (b) => b === btn);
      markDirty(false);
    });

    // Optimize controls
    $("qualityRange").addEventListener("input", (e) => {
      $("qualityMeta").textContent = `Quality ${e.target.value}`;
      markDirty(true);
    });
    $("losslessToggle").addEventListener("change", (e) => {
      $("qualityRange").disabled = e.target.checked;
      $("qualityMeta").textContent = e.target.checked
        ? "Lossless"
        : `Quality ${$("qualityRange").value}`;
      markDirty(true);
    });
    $("dropFramesSelect").addEventListener("change", () => markDirty(false));

    $("fpsPills").addEventListener("click", (e) => {
      const pill = e.target.closest(".pill");
      if (!pill) return;
      $("fpsInput").value = pill.dataset.fps;
      setActivePill($("fpsPills"), (b) => b === pill);
      markDirty(true);
    });
    $("fpsInput").addEventListener("input", () => {
      const val = $("fpsInput").value.trim();
      setActivePill($("fpsPills"), (b) => b.dataset.fps === val);
      markDirty(true);
    });
    $("effortSeg").addEventListener("click", (e) => {
      const btn = e.target.closest(".seg-btn");
      if (!btn) return;
      state.effort = parseInt(btn.dataset.effort, 10);
      setActiveSeg($("effortSeg"), (b) => b === btn);
      markDirty(true);
    });

    // Discord upload limit presets & per-clip bypass
    $("discordTierPills").addEventListener("click", (e) => {
      const pill = e.target.closest(".pill");
      if (!pill) return;
      const tier = pill.dataset.tier || "none";
      state.activeDiscordTier = tier;
      $("targetToggle").checked = false;
      $("targetControls").classList.add("hidden");
      renderLimitUI();
      markDirty(false);
    });
    $("toggleLimitBypassBtn").addEventListener("click", () => {
      const lim = getEffectiveLimitInfo();
      if (lim.active) {
        state.activeDiscordTier = "none";
        $("targetToggle").checked = false;
        $("targetControls").classList.add("hidden");
      } else if (lim.defaultTier.key !== "none") {
        state.activeDiscordTier = lim.defaultTier.key;
      }
      renderLimitUI();
      markDirty(false);
    });

    // Startup Discord Tier modal
    $("discordTierCardList").addEventListener("click", (e) => {
      const card = e.target.closest(".tier-card");
      if (!card) return;
      selectStartupDiscordTierCard(card.dataset.tier || "free");
    });
    $("discordTierCardList").addEventListener("dblclick", (e) => {
      const card = e.target.closest(".tier-card");
      if (!card) return;
      saveStartupDiscordTier(card.dataset.tier || "free");
    });
    $("discordTierConfirmBtn").addEventListener("click", () => {
      saveStartupDiscordTier(state.startupSelectedTier || "free");
    });
    $("discordTierSkipBtn").addEventListener("click", () => {
      saveStartupDiscordTier("none");
    });

    // Target file size controls
    $("targetToggle").addEventListener("change", (e) => {
      $("targetControls").classList.toggle("hidden", !e.target.checked);
      renderLimitUI();
      markDirty(false);
    });
    $("targetValueInput").addEventListener("input", () => {
      renderLimitUI();
      markDirty(false);
    });
    $("autoDownscaleToggle").addEventListener("change", () => markDirty(false));
    $("targetUnitSeg").addEventListener("click", (e) => {
      const btn = e.target.closest(".seg-btn");
      if (!btn) return;
      const newUnit = btn.dataset.unit;
      if (newUnit !== state.targetUnit) {
        const cur = parseFloat($("targetValueInput").value) || 0;
        if (cur > 0) {
          $("targetValueInput").value = newUnit === "KB"
            ? String(Math.round(cur * 1024))
            : String(Number((cur / 1024).toFixed(2)));
        }
        state.targetUnit = newUnit;
        setActiveSeg($("targetUnitSeg"), (b) => b === btn);
        renderLimitUI();
        markDirty(false);
      }
    });
    document.querySelectorAll(".preset-target").forEach((btn) => {
      btn.addEventListener("click", () => {
        const val = btn.dataset.val;
        const unit = btn.dataset.unit;
        state.targetUnit = unit;
        $("targetValueInput").value = val;
        setActiveSeg($("targetUnitSeg"), (b) => b.dataset.unit === unit);
        renderLimitUI();
        markDirty(false);
      });
    });

    // More options
    $("outputFormatSeg").addEventListener("click", (e) => {
      const btn = e.target.closest(".seg-btn");
      if (!btn) return;
      const fmt = btn.dataset.format === "gif" ? "gif" : "webp";
      if (fmt === state.outputFormat) return;
      state.outputFormat = fmt;
      updateOutputFormatUI();
      markDirty(false);
    });
    $("speedPills").addEventListener("click", (e) => {
      const pill = e.target.closest(".pill");
      if (!pill) return;
      setActivePill($("speedPills"), (b) => b === pill);
      markDirty(false);
    });
    $("loopSelect").addEventListener("change", (e) => {
      $("loopCustomInput").classList.toggle("hidden", e.target.value !== "custom");
      markDirty(false);
    });
    $("loopCustomInput").addEventListener("input", () => markDirty(false));
    $("reverseToggle").addEventListener("change", () => markDirty(false));
    $("boomerangToggle").addEventListener("change", () => markDirty(false));
    $("animTrimStartInput").addEventListener("input", () => markDirty(false));
    $("animTrimEndInput").addEventListener("input", () => markDirty(false));

    $("frameDelayInput").addEventListener("change", async (e) => {
      if (state.app?.source?.kind !== "sequence") return;
      const val = Math.max(10, Math.min(10000, parseInt(e.target.value, 10) || 100));
      const data = await apiFetch("/api/sequence/update", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ delay_ms: val }),
      });
      markDirty(false);
      renderApp(data);
    });

    // Visual timeline trim bar events
    mainTrimCtrl.bind();

    // Convert & Save
    $("convertBtn").addEventListener("click", () => handleConvert());
    $("saveAsCopyBtn").addEventListener("click", () => handleConvert("copy"));
    $("cancelConvertBtn").addEventListener("click", async () => {
      const jobId = state.activeConvertJobId;
      if (!jobId) return;
      $("cancelConvertBtn").disabled = true;
      $("cancelConvertBtn").textContent = "Cancelling...";
      try {
        await apiFetch(`/api/jobs/${jobId}/cancel`, { method: "POST" });
      } catch (_) {}
    });
    $("saveCopyPrimaryBtn").addEventListener("click", () => handleConvert("copy"));
    $("savePrimaryBtn").addEventListener("click", () => {
      const target = state.app?.settings?.default_save_target || "library";
      if (target === "custom") handleQuickSave();
      else handleSaveToLibrary();
    });
    $("saveAsQuickBtn").addEventListener("click", handleSaveAs);
    $("saveStatusActionBtn").addEventListener("click", () => {
      if (state.savedOutputInfo?.actionFn) state.savedOutputInfo.actionFn();
    });
    $("backToLibraryBtn").addEventListener("click", () => switchNav("library"));
    $("backToLibFooterBtn").addEventListener("click", () => switchNav("library"));
    $("outputNameInput").addEventListener("input", () => {
      state.customNameDirty = true;
    });
    $("saveFolderSelect").addEventListener("change", () => {
      $("saveFolderSelect").dataset.userPicked = "1";
    });
    $("saveAsBtn").addEventListener("click", handleSaveAs);
    $("saveLibraryBtn").addEventListener("click", handleSaveToLibrary);
    $("copyOutputBtn").addEventListener("click", handleCopyOutput);
    $("quickSaveBtn").addEventListener("click", handleQuickSave);

    // Toast action button
    $("toastActionBtn").addEventListener("click", () => {
      if (state.toastActionFn) state.toastActionFn();
      $("toast").classList.add("hidden");
    });

    // Subtle first-convert popout actions
    $("subtlePopoutPrimaryBtn").addEventListener("click", async () => {
      const p = state.activePopout;
      dismissSubtlePopout(false);
      if (p?.onPrimary) await p.onPrimary();
    });
    $("subtlePopoutSecondaryBtn").addEventListener("click", async () => {
      const p = state.activePopout;
      dismissSubtlePopout(false);
      if (p?.onSecondary) await p.onSecondary();
    });
    $("subtlePopoutCloseBtn").addEventListener("click", () => dismissSubtlePopout(true));

    // Library controls
    $("railAllBtn").addEventListener("click", () => {
      resetBulkDeleteArm();
      state.libFolder = "__all__";
      loadLibrary();
    });
    $("railFavBtn").addEventListener("click", () => {
      resetBulkDeleteArm();
      state.libFolder = "__favorites__";
      loadLibrary();
    });
    $("railUnsortedBtn").addEventListener("click", () => {
      resetBulkDeleteArm();
      state.libFolder = "";
      loadLibrary();
    });
    $("railEmotesBtn").addEventListener("click", () => {
      resetBulkDeleteArm();
      state.libFolder = "Emotes";
      loadLibrary();
    });
    $("railEmotesBtn").addEventListener("dragover", (e) => {
      if (!state.draggingItemPath) return;
      e.preventDefault();
      $("railEmotesBtn").classList.add("drop-target");
    });
    $("railEmotesBtn").addEventListener("dragleave", () => {
      $("railEmotesBtn").classList.remove("drop-target");
    });
    $("railEmotesBtn").addEventListener("drop", async (e) => {
      $("railEmotesBtn").classList.remove("drop-target");
      if (!state.draggingItemPath) return;
      e.preventDefault();
      e.stopPropagation();
      const itemPath = state.draggingItemPath;
      state.draggingItemPath = null;
      if (state.libSelectMode && state.libSelected.has(itemPath) && state.libSelected.size > 1) {
        await moveSelectedItems("Emotes", true);
      } else {
        await moveLibraryItem(itemPath, "Emotes");
      }
    });
    $("lightboxFavBtn").addEventListener("click", () => {
      if (state.lightboxItem) toggleLibraryFavorite(state.lightboxItem.rel_path, $("lightboxFavBtn"));
    });
    $("railUnsortedBtn").addEventListener("dragover", (e) => {
      if (!state.draggingItemPath) return;
      e.preventDefault();
      $("railUnsortedBtn").classList.add("drop-target");
    });
    $("railUnsortedBtn").addEventListener("dragleave", () => {
      $("railUnsortedBtn").classList.remove("drop-target");
    });
    $("railUnsortedBtn").addEventListener("drop", async (e) => {
      $("railUnsortedBtn").classList.remove("drop-target");
      if (!state.draggingItemPath) return;
      e.preventDefault();
      e.stopPropagation();
      const itemPath = state.draggingItemPath;
      state.draggingItemPath = null;
      if (state.libSelectMode && state.libSelected.has(itemPath) && state.libSelected.size > 1) {
        await moveSelectedItems("", false);
      } else {
        await moveLibraryItem(itemPath, "");
      }
    });

    // Direct import to Library & selection mode
    $("libraryImportBtn").addEventListener("click", handleLibraryImport);
    $("libraryImportInput").addEventListener("change", async (e) => {
      const files = e.target.files;
      await uploadLibraryImportFiles(files);
      e.target.value = "";
    });
    $("librarySelectBtn").addEventListener("click", () => setSelectMode(!state.libSelectMode));
    $("bulkDoneBtn").addEventListener("click", () => setSelectMode(false));
    $("bulkSelectAllBtn").addEventListener("click", () => {
      const visibleItems = state.libData?.items || [];
      if (visibleItems.length && state.libSelected.size === visibleItems.length) {
        state.libSelected.clear();
      } else {
        visibleItems.forEach((it) => state.libSelected.add(it.rel_path));
      }
      updateBulkBar();
      if (state.libData) renderLibrary(state.libData);
    });
    $("bulkMoveBtn").addEventListener("click", openMoveModal);
    $("bulkDeleteBtn").addEventListener("click", deleteSelectedItems);

    // Move modal events
    $("closeMoveModalBtn").addEventListener("click", closeMoveModal);
    $("moveModal").addEventListener("click", (e) => {
      if (e.target === $("moveModal")) closeMoveModal();
    });
    $("moveNewFolderForm").addEventListener("submit", async (e) => {
      e.preventDefault();
      const name = $("moveNewFolderInput").value.trim();
      if (!name) return;
      await moveSelectedItems(name, true);
    });
    $("newFolderBtn").addEventListener("click", () => {
      const form = $("newFolderForm");
      form.classList.toggle("hidden");
      if (!form.classList.contains("hidden")) {
        $("newFolderInput").value = "";
        $("newFolderInput").focus();
      }
    });
    $("newFolderForm").addEventListener("submit", async (e) => {
      e.preventDefault();
      const name = $("newFolderInput").value.trim();
      if (!name) return;
      try {
        const res = await apiFetch("/api/library/folders", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ name }),
        });
        $("newFolderForm").classList.add("hidden");
        $("newFolderInput").value = "";
        if (res.state) {
          state.app = res.state;
          syncSettingsUI(res.state);
        }
        state.libFolder = res.folder.name;
        loadLibrary();
        showToast(`Created folder "${res.folder.name}"`);
      } catch (err) {
        showToast(err.message);
      }
    });
    $("librarySearchInput").addEventListener("input", (e) => {
      clearTimeout(state.searchDebounce);
      state.searchDebounce = setTimeout(() => {
        state.libSearch = e.target.value;
        loadLibrary();
      }, 150);
    });
    $("librarySortSelect").addEventListener("change", (e) => {
      state.libSort = e.target.value;
      loadLibrary();
    });
    $("libraryRefreshBtn").addEventListener("click", loadLibrary);
    $("openLibraryFolderBtn").addEventListener("click", () => {
      if (hasBridge()) window.pywebview.api.open_library_folder();
    });

    // Lightbox events
    $("closeLightboxBtn").addEventListener("click", closeLightbox);
    $("lightboxModal").addEventListener("click", (e) => {
      if (e.target === $("lightboxModal")) closeLightbox();
    });
    $("lightboxCheckerBtn").addEventListener("click", (e) => {
      const btn = e.currentTarget;
      const active = btn.getAttribute("aria-pressed") === "true";
      btn.setAttribute("aria-pressed", String(!active));
      $("lightboxStage").classList.toggle("checker", !active);
    });
    $("lightboxRenameBtn").addEventListener("click", async () => {
      const item = state.lightboxItem;
      if (!item) return;
      const newName = $("lightboxRenameInput").value.trim();
      if (!newName || newName === item.stem) return;
      try {
        // Release image handle before renaming on Windows
        $("lightboxImage").src = "";
        const res = await apiFetch("/api/library/items/rename", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ rel_path: item.rel_path, new_name: newName }),
        });
        if (res.state) {
          state.app = res.state;
          syncSettingsUI(res.state);
        }
        openLightbox(res.item);
        loadLibrary();
        showToast("Renamed item");
      } catch (err) {
        $("lightboxImage").src = `/media/library/${encodeRelPath(item.rel_path)}?t=${Date.now()}`;
        showToast(err.message);
      }
    });
    $("lightboxRenameInput").addEventListener("keydown", (e) => {
      if (e.key === "Enter") {
        e.preventDefault();
        $("lightboxRenameBtn").click();
      }
    });
    $("lightboxMoveSelect").addEventListener("change", async (e) => {
      const item = state.lightboxItem;
      if (!item) return;
      const targetFolder = e.target.value;
      try {
        $("lightboxImage").src = "";
        const res = await apiFetch("/api/library/items/move", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ rel_path: item.rel_path, target_folder: targetFolder }),
        });
        if (res.state) {
          state.app = res.state;
          syncSettingsUI(res.state);
        }
        openLightbox(res.item);
        loadLibrary();
        showToast(targetFolder ? `Moved to ${targetFolder}` : "Moved to Unsorted");
      } catch (err) {
        $("lightboxImage").src = `/media/library/${encodeRelPath(item.rel_path)}?t=${Date.now()}`;
        showToast(err.message);
      }
    });
    $("lightboxCopyBtn").addEventListener("click", () => {
      if (state.lightboxItem) copyLibraryItem(state.lightboxItem.rel_path, $("lightboxCopyBtn"));
    });
    $("lightboxTrimBtn").addEventListener("click", () => {
      if (state.lightboxItem) openTrimModal(state.lightboxItem.rel_path);
    });
    $("lightboxEditBtn").addEventListener("click", () => {
      if (state.lightboxItem) openLibraryItemInConverter(state.lightboxItem.rel_path);
    });
    $("lightboxEmoteBtn").addEventListener("click", () => {
      if (state.lightboxItem) {
        const rel = state.lightboxItem.rel_path;
        closeLightbox();
        loadEmoteFromLibrary(rel);
      }
    });

    // Emote Maker wiring
    $("emoteTabPreview").addEventListener("click", () => {
      state.emote.viewTab = "preview";
      renderEmoteView();
    });
    $("emoteTabResult").addEventListener("click", () => {
      if (!state.emote.data?.output) return;
      if (state.emote.cropMode) setEmoteCropMode(false);
      state.emote.viewTab = "result";
      renderEmoteView();
    });
    $("emoteCropBtn").addEventListener("click", () => setEmoteCropMode(!state.emote.cropMode));
    $("emoteCropDoneBtn").addEventListener("click", () => setEmoteCropMode(false));
    $("emoteCropResetBtn").addEventListener("click", () => resetEmoteCrop(false));
    $("emoteCropRatioPills").addEventListener("click", (e) => {
      const pill = e.target.closest(".pill");
      if (!pill) return;
      applyEmoteCropAspectRatio(pill.dataset.ratio || "");
    });
    const syncEmoteCropFromInputs = () => {
      const src = state.emote.data?.source;
      if (!src) return;
      const next = normalizeCropRect({
        x: parseInt($("emoteCropXInput").value, 10) || 0,
        y: parseInt($("emoteCropYInput").value, 10) || 0,
        w: parseInt($("emoteCropWInput").value, 10) || src.width,
        h: parseInt($("emoteCropHInput").value, 10) || src.height,
      }, src);
      state.emote.crop = next;
      if (state.emote.cropRatio && Math.abs((next.w / next.h) - state.emote.cropRatio) > 0.03) {
        state.emote.cropRatio = null;
        setActivePill($("emoteCropRatioPills"), (b) => b.dataset.ratio === "");
      }
      renderEmoteCropBox();
      updateEmoteCropIndicator();
      markEmoteDirty(false);
    };
    ["emoteCropXInput", "emoteCropYInput", "emoteCropWInput", "emoteCropHInput"].forEach((id) => {
      $(id).addEventListener("change", syncEmoteCropFromInputs);
    });
    const emoteCropBoxEl = $("emoteCropBox");
    emoteCropBoxEl.addEventListener("pointerdown", (e) => {
      const src = state.emote.data?.source;
      const rect = state.emote.cropOverlayRect;
      if (!src || !rect || !state.emote.cropMode) return;
      e.preventDefault();
      e.stopPropagation();
      const handle = e.target.closest("[data-handle]")?.dataset.handle || "move";
      const cur = state.emote.crop || { x: 0, y: 0, w: src.width, h: src.height };
      state.emote.cropDrag = {
        handle,
        startX: e.clientX,
        startY: e.clientY,
        orig: { ...cur },
      };
      emoteCropBoxEl.setPointerCapture(e.pointerId);
    });
    emoteCropBoxEl.addEventListener("pointermove", (e) => {
      const drag = state.emote.cropDrag;
      const src = state.emote.data?.source;
      const rect = state.emote.cropOverlayRect;
      if (!drag || !src || !rect) return;
      e.preventDefault();
      const dx = ((e.clientX - drag.startX) / rect.width) * src.width;
      const dy = ((e.clientY - drag.startY) / rect.height) * src.height;
      const o = drag.orig;
      const minW = Math.min(16, src.width);
      const minH = Math.min(16, src.height);
      const h = drag.handle;

      if (h === "move") {
        state.emote.crop = normalizeCropRect({ x: o.x + dx, y: o.y + dy, w: o.w, h: o.h }, src);
      } else {
        let left = o.x;
        let top = o.y;
        let right = o.x + o.w;
        let bottom = o.y + o.h;

        if (h.includes("w")) left = Math.max(0, Math.min(right - minW, o.x + dx));
        if (h.includes("e")) right = Math.min(src.width, Math.max(left + minW, o.x + o.w + dx));
        if (h.includes("n")) top = Math.max(0, Math.min(bottom - minH, o.y + dy));
        if (h.includes("s")) bottom = Math.min(src.height, Math.max(top + minH, o.y + o.h + dy));

        let nw = right - left;
        let nh = bottom - top;
        const ratio = state.emote.cropRatio;

        if (ratio) {
          if (h === "n" || h === "s") {
            const cx = (left + right) / 2;
            nw = nh * ratio;
            if (nw > src.width) { nw = src.width; nh = nw / ratio; }
            if (nw < minW) { nw = minW; nh = nw / ratio; }
            left = Math.max(0, Math.min(src.width - nw, cx - nw / 2));
            right = left + nw;
            if (h === "n") top = bottom - nh;
            else bottom = top + nh;
          } else if (h === "e" || h === "w") {
            const cy = (top + bottom) / 2;
            nh = nw / ratio;
            if (nh > src.height) { nh = src.height; nw = nh * ratio; }
            if (nh < minH) { nh = minH; nw = nh * ratio; }
            top = Math.max(0, Math.min(src.height - nh, cy - nh / 2));
            bottom = top + nh;
            if (h === "w") left = right - nw;
            else right = left + nw;
          } else {
            nh = nw / ratio;
            const maxH = h.includes("n") ? bottom : (src.height - top);
            if (nh > maxH) { nh = maxH; nw = nh * ratio; }
            const maxW = h.includes("w") ? right : (src.width - left);
            if (nw > maxW) { nw = maxW; nh = nw / ratio; }
            if (nw < minW) { nw = minW; nh = nw / ratio; }
            if (nh < minH) { nh = minH; nw = nh * ratio; }
            if (h.includes("w")) left = right - nw;
            else right = left + nw;
            if (h.includes("n")) top = bottom - nh;
            else bottom = top + nh;
          }
        }
        state.emote.crop = normalizeCropRect({ x: left, y: top, w: right - left, h: bottom - top }, src);
      }

      renderEmoteCropBox();
      updateEmoteCropIndicator();
      markEmoteDirty(false);
    });
    const endEmoteCropDrag = (e) => {
      if (!state.emote.cropDrag) return;
      state.emote.cropDrag = null;
      try { emoteCropBoxEl.releasePointerCapture(e.pointerId); } catch (_) {}
    };
    emoteCropBoxEl.addEventListener("pointerup", endEmoteCropDrag);
    emoteCropBoxEl.addEventListener("pointercancel", endEmoteCropDrag);
    $("emoteCropSourceVideo").addEventListener("loadedmetadata", () => {
      if (state.emote.cropMode) syncEmoteCropOverlayBounds();
    });
    $("emoteCropSourceImg").addEventListener("load", () => {
      if (state.emote.cropMode) syncEmoteCropOverlayBounds();
    });
    if (typeof ResizeObserver !== "undefined") {
      const emoteRo = new ResizeObserver(() => {
        if (state.emote.cropMode) syncEmoteCropOverlayBounds();
      });
      emoteRo.observe($("emoteCanvas"));
    }
    $("emoteCheckerBtn").addEventListener("click", (e) => {
      state.emote.checker = !state.emote.checker;
      e.currentTarget.setAttribute("aria-pressed", String(state.emote.checker));
      $("emoteCanvas").classList.toggle("checker", state.emote.checker);
    });
    $("emoteClearBtn").addEventListener("click", async () => {
      try {
        const data = await apiFetch("/api/emote/clear", { method: "POST" });
        state.emote.data = data;
        state.emote.viewTab = "preview";
        state.emote.customNameDirty = false;
        state.emote.dirty = false;
        state.emote.savedEmoteInfo = null;
        state.emote.panX = 0.5;
        state.emote.panY = 0.5;
        resetEmoteCrop(true);
        initEmoteTrimForSource(null);
        $("emoteError").classList.add("hidden");
        renderEmoteView();
      } catch (err) {
        showToast(err.message);
      }
    });

    // Emote Maker visual timeline trim controls
    emoteTrimCtrl.bind();
    $("emoteOpenFileBtn").addEventListener("click", handleEmoteOpenFile);
    $("emoteSwapFileBtn").addEventListener("click", handleEmoteOpenFile);
    $("emoteFileInput").addEventListener("change", (e) => {
      if (e.target.files?.length) uploadEmoteFile(e.target.files[0]);
      e.target.value = "";
    });
    $("emotePickLibraryBtn").addEventListener("click", openEmoteLibraryModal);
    $("emoteSwapLibBtn").addEventListener("click", openEmoteLibraryModal);
    $("closeEmoteLibModalBtn").addEventListener("click", closeEmoteLibraryModal);
    $("emoteLibraryModal").addEventListener("click", (e) => {
      if (e.target === $("emoteLibraryModal")) closeEmoteLibraryModal();
    });
    $("emoteLibSearchInput").addEventListener("input", () => renderEmoteLibGrid());

    $("emotePresetGrid").addEventListener("click", (e) => {
      const card = e.target.closest(".emote-preset-card");
      if (!card) return;
      state.emote.width = parseInt(card.dataset.w, 10) || 128;
      state.emote.height = parseInt(card.dataset.h, 10) || 128;
      $("emoteWidthInput").value = String(state.emote.width);
      $("emoteHeightInput").value = String(state.emote.height);
      markEmoteDirty(true);
      persistEmotePrefs();
      renderEmoteView();
    });
    const syncEmoteDimsFromInput = () => {
      const maxDim = state.emote.enforce7tv ? 1000 : 4096;
      state.emote.width = Math.max(16, Math.min(maxDim, parseInt($("emoteWidthInput").value, 10) || 128));
      state.emote.height = Math.max(16, Math.min(maxDim, parseInt($("emoteHeightInput").value, 10) || 128));
      $("emoteWidthInput").value = String(state.emote.width);
      $("emoteHeightInput").value = String(state.emote.height);
      markEmoteDirty(true);
      persistEmotePrefs();
      renderEmoteView();
    };
    $("emoteWidthInput").addEventListener("change", syncEmoteDimsFromInput);
    $("emoteHeightInput").addEventListener("change", syncEmoteDimsFromInput);

    $("emoteFitModeSeg").addEventListener("click", (e) => {
      const btn = e.target.closest(".seg-btn");
      if (!btn) return;
      state.emote.fitMode = btn.dataset.fit || "stretch";
      markEmoteDirty(true);
      persistEmotePrefs();
      renderEmoteView();
    });

    // Interactive drag-to-reposition panning inside Fit Mode -> Crop (cover)
    const emoteLiveBoxEl = $("emoteLiveBox");
    const resetEmotePan = () => {
      state.emote.panX = 0.5;
      state.emote.panY = 0.5;
      markEmoteDirty(false);
      renderEmoteView();
    };
    $("emotePanResetBtn").addEventListener("click", (e) => {
      e.stopPropagation();
      resetEmotePan();
    });
    emoteLiveBoxEl.addEventListener("dblclick", () => {
      if (state.emote.fitMode === "cover" && state.emote.viewTab === "preview" && !state.emote.cropMode) {
        resetEmotePan();
      }
    });
    emoteLiveBoxEl.addEventListener("pointerdown", (e) => {
      if (e.button !== 0) return;
      if (e.target.closest("#emotePanResetBtn")) return;
      const src = state.emote.data?.source;
      const canPan = src && state.emote.fitMode === "cover" && state.emote.viewTab === "preview" && !state.emote.cropMode;
      if (!canPan) return;
      const base = getActiveEmoteCrop() || { x: 0, y: 0, w: src.width, h: src.height };
      const boxRect = emoteLiveBoxEl.getBoundingClientRect();
      const boxW = boxRect.width || 1;
      const boxH = boxRect.height || 1;
      const baseAspect = base.w / base.h;
      const boxAspect = boxW / boxH;
      let overflowX = 0;
      let overflowY = 0;
      if (baseAspect > boxAspect) {
        overflowX = boxH * baseAspect - boxW;
      } else {
        overflowY = boxW / baseAspect - boxH;
      }
      if (overflowX <= 1 && overflowY <= 1) return;
      e.preventDefault();
      state.emote.panDrag = {
        startX: e.clientX,
        startY: e.clientY,
        origPanX: state.emote.panX,
        origPanY: state.emote.panY,
        overflowX,
        overflowY,
      };
      emoteLiveBoxEl.classList.add("is-panning");
      try { emoteLiveBoxEl.setPointerCapture(e.pointerId); } catch (_) {}
    });
    emoteLiveBoxEl.addEventListener("pointermove", (e) => {
      const drag = state.emote.panDrag;
      if (!drag) return;
      e.preventDefault();
      if (drag.overflowX > 1) {
        state.emote.panX = Math.max(0, Math.min(1, drag.origPanX - (e.clientX - drag.startX) / drag.overflowX));
      }
      if (drag.overflowY > 1) {
        state.emote.panY = Math.max(0, Math.min(1, drag.origPanY - (e.clientY - drag.startY) / drag.overflowY));
      }
      markEmoteDirty(false);
      renderEmoteView();
    });
    const endEmotePan = (e) => {
      if (!state.emote.panDrag) return;
      state.emote.panDrag = null;
      emoteLiveBoxEl.classList.remove("is-panning");
      try { emoteLiveBoxEl.releasePointerCapture(e.pointerId); } catch (_) {}
    };
    emoteLiveBoxEl.addEventListener("pointerup", endEmotePan);
    emoteLiveBoxEl.addEventListener("pointercancel", endEmotePan);
    $("emoteFormatSeg").addEventListener("click", (e) => {
      const btn = e.target.closest(".seg-btn");
      if (!btn) return;
      state.emote.format = btn.dataset.format === "gif" ? "gif" : "webp";
      markEmoteDirty(true);
      persistEmotePrefs();
      renderEmoteView();
    });
    $("emoteQualityRange").addEventListener("input", (e) => {
      state.emote.quality = parseInt(e.target.value, 10) || 85;
      $("emoteQualityMeta").textContent = `Quality ${state.emote.quality}`;
      markEmoteDirty(false);
    });
    $("emoteQualityRange").addEventListener("change", () => {
      persistEmotePrefs();
    });
    $("emoteEnforce7tvToggle").addEventListener("change", (e) => {
      state.emote.enforce7tv = e.target.checked;
      $("emoteWidthInput").max = state.emote.enforce7tv ? "1000" : "4096";
      $("emoteHeightInput").max = state.emote.enforce7tv ? "1000" : "4096";
      if (state.emote.enforce7tv) {
        if (state.emote.width > 1000) state.emote.width = 1000;
        if (state.emote.height > 1000) state.emote.height = 1000;
        $("emoteWidthInput").value = String(state.emote.width);
        $("emoteHeightInput").value = String(state.emote.height);
      }
      markEmoteDirty(true);
      persistEmotePrefs();
      renderEmoteView();
    });
    $("emoteNameInput").addEventListener("input", () => {
      state.emote.customNameDirty = true;
    });
    $("emoteGenerateBtn").addEventListener("click", handleGenerateEmote);
    $("emoteCopyBtn").addEventListener("click", handleEmoteCopy);
    $("emoteSaveLibBtn").addEventListener("click", handleEmoteSaveToLibrary);
    $("emoteSaveAsBtn").addEventListener("click", handleEmoteSaveAs);
    $("emoteSaveStatusViewBtn").addEventListener("click", () => {
      state.libFolder = "Emotes";
      switchNav("library");
    });

    // Trim modal events
    $("closeTrimModalBtn").addEventListener("click", closeTrimModal);
    $("trimCancelBtn").addEventListener("click", closeTrimModal);
    $("trimModal").addEventListener("click", (e) => {
      if (e.target === $("trimModal")) closeTrimModal();
    });
    $("trimModalCheckerBtn").addEventListener("click", (e) => {
      const btn = e.currentTarget;
      const active = btn.getAttribute("aria-pressed") === "true";
      btn.setAttribute("aria-pressed", String(!active));
      $("trimModalStage").classList.toggle("checker", !active);
    });
    // Segra-style Library Trim Modal timeline interactions
    (() => {
      const track = $("trimModalTrack");
      const ruler = $("trimModalRuler");
      const hoverLine = $("trimModalHoverLine");
      const hoverTip = $("trimModalHoverTip");
      const startHandle = track?.querySelector(".trim-handle-start");
      const endHandle = track?.querySelector(".trim-handle-end");
      let dragMode = null;

      const clientXToFrame = (clientX) => {
        const meta = state.trimMeta;
        if (!meta || !track) return 0;
        const maxIdx = Math.max(0, meta.frame_count - 1);
        const rect = track.getBoundingClientRect();
        const frac = Math.max(0, Math.min(1, (clientX - rect.left) / Math.max(1, rect.width)));
        return Math.round(frac * maxIdx);
      };

      const showHover = (clientX) => {
        const meta = state.trimMeta;
        if (!meta || !track || dragMode) return;
        const rect = track.getBoundingClientRect();
        const frac = Math.max(0, Math.min(1, (clientX - rect.left) / Math.max(1, rect.width)));
        const idx = clientXToFrame(clientX);
        hoverLine.style.left = `${frac * 100}%`;
        hoverLine.classList.remove("hidden");
        hoverTip.style.left = `${Math.max(5, Math.min(95, frac * 100))}%`;
        hoverTip.textContent = `#${idx + 1} · ${formatTimelineTime(frameTimeMs(idx) / 1000, true)}`;
        hoverTip.classList.remove("hidden");
      };

      const hideHover = () => {
        hoverLine.classList.add("hidden");
        hoverTip.classList.add("hidden");
      };

      const onDown = (e) => {
        if (e.button !== 0 || !state.trimMeta) return;
        e.preventDefault();
        hideHover();
        stopTrimPlayback();
        const handleEl = e.target.closest?.(".trim-handle");
        const fIdx = clientXToFrame(e.clientX);
        if (handleEl?.dataset.handle === "start") {
          dragMode = "start";
          startHandle?.classList.add("is-dragging");
          state.trimStart = Math.min(state.trimEnd, fIdx);
          updateTrimModalUI(state.trimStart, false);
        } else if (handleEl?.dataset.handle === "end") {
          dragMode = "end";
          endHandle?.classList.add("is-dragging");
          state.trimEnd = Math.max(state.trimStart, fIdx);
          updateTrimModalUI(state.trimEnd, false);
        } else {
          dragMode = "playhead";
          showTrimFrame(fIdx, false);
        }
        try { e.currentTarget.setPointerCapture(e.pointerId); } catch (_) {}
      };

      const onMove = (e) => {
        if (!dragMode) {
          showHover(e.clientX);
          return;
        }
        const fIdx = clientXToFrame(e.clientX);
        if (dragMode === "start") {
          state.trimStart = Math.max(0, Math.min(state.trimEnd, fIdx));
          updateTrimModalUI(state.trimStart, false);
        } else if (dragMode === "end") {
          const maxIdx = Math.max(0, (state.trimMeta?.frame_count || 1) - 1);
          state.trimEnd = Math.max(state.trimStart, Math.min(maxIdx, fIdx));
          updateTrimModalUI(state.trimEnd, false);
        } else if (dragMode === "playhead") {
          showTrimFrame(fIdx, false);
        }
      };

      const onUp = (e) => {
        if (!dragMode) return;
        const settled = state.trimPlayIdx;
        dragMode = null;
        startHandle?.classList.remove("is-dragging");
        endHandle?.classList.remove("is-dragging");
        try { e.currentTarget.releasePointerCapture(e.pointerId); } catch (_) {}
        showTrimFrame(settled, true);
      };

      [track, ruler].forEach((node) => {
        if (!node) return;
        node.addEventListener("pointerdown", onDown);
        node.addEventListener("pointermove", onMove);
        node.addEventListener("pointerup", onUp);
        node.addEventListener("pointercancel", onUp);
        node.addEventListener("pointerleave", hideHover);
      });
    })();

    $("trimModalSetStartBtn").addEventListener("click", () => {
      if (!state.trimMeta) return;
      stopTrimPlayback();
      const maxIdx = Math.max(0, state.trimMeta.frame_count - 1);
      const cur = Math.max(0, Math.min(maxIdx, state.trimPlayIdx || 0));
      state.trimStart = cur;
      if (state.trimStart > state.trimEnd) state.trimEnd = maxIdx;
      updateTrimModalUI(state.trimStart);
      flashTrimModalHandle("start");
    });
    $("trimModalSetEndBtn").addEventListener("click", () => {
      if (!state.trimMeta) return;
      stopTrimPlayback();
      const maxIdx = Math.max(0, state.trimMeta.frame_count - 1);
      const cur = Math.max(0, Math.min(maxIdx, state.trimPlayIdx || 0));
      state.trimEnd = cur;
      if (state.trimEnd < state.trimStart) state.trimStart = 0;
      updateTrimModalUI(state.trimEnd);
      flashTrimModalHandle("end");
    });
    $("trimModalResetBtn").addEventListener("click", () => {
      if (!state.trimMeta) return;
      stopTrimPlayback();
      state.trimStart = 0;
      state.trimEnd = Math.max(0, state.trimMeta.frame_count - 1);
      updateTrimModalUI(0);
      flashTrimModalHandle("start");
      flashTrimModalHandle("end");
    });
    $("trimStartDecBtn").addEventListener("click", () => {
      stopTrimPlayback();
      state.trimStart = Math.max(0, state.trimStart - 1);
      updateTrimModalUI(state.trimStart);
    });
    $("trimStartIncBtn").addEventListener("click", () => {
      stopTrimPlayback();
      state.trimStart = Math.min(state.trimEnd, state.trimStart + 1);
      updateTrimModalUI(state.trimStart);
    });
    $("trimEndDecBtn").addEventListener("click", () => {
      stopTrimPlayback();
      state.trimEnd = Math.max(state.trimStart, state.trimEnd - 1);
      updateTrimModalUI(state.trimEnd);
    });
    $("trimEndIncBtn").addEventListener("click", () => {
      stopTrimPlayback();
      const maxIdx = Math.max(0, (state.trimMeta?.frame_count || 1) - 1);
      state.trimEnd = Math.min(maxIdx, state.trimEnd + 1);
      updateTrimModalUI(state.trimEnd);
    });
    $("trimPlayBtn").addEventListener("click", () => {
      if (state.trimPlaying) {
        stopTrimPlayback();
      } else {
        state.trimPlaying = true;
        if (state.trimPlayIdx < state.trimStart || state.trimPlayIdx >= state.trimEnd) {
          state.trimPlayIdx = state.trimStart;
        }
        setTrimModalPlayVisual(true);
        stepTrimPlayback();
      }
    });
    $("trimSaveCopyBtn").addEventListener("click", () => applyTrimModal(false));
    $("trimReplaceBtn").addEventListener("click", () => applyTrimModal(true));
    $("lightboxRevealBtn").addEventListener("click", () => {
      const item = state.lightboxItem;
      if (!item) return;
      if (hasBridge()) {
        window.pywebview.api.reveal_library_item(item.rel_path);
      } else {
        const a = document.createElement("a");
        a.href = `/media/library/${encodeRelPath(item.rel_path)}?download=1`;
        a.download = item.name;
        document.body.appendChild(a);
        a.click();
        a.remove();
      }
    });
    $("lightboxDeleteBtn").addEventListener("click", () => {
      if (state.lightboxItem) deleteLibraryItem(state.lightboxItem.rel_path);
    });

    // Delete folder confirmation modal
    $("closeDeleteFolderBtn").addEventListener("click", closeDeleteFolderModal);
    $("deleteFolderCancelBtn").addEventListener("click", closeDeleteFolderModal);
    $("deleteFolderModal").addEventListener("click", (e) => {
      if (e.target === $("deleteFolderModal")) closeDeleteFolderModal();
    });
    $("deleteFolderKeepBtn").addEventListener("click", () => confirmDeleteFolder(true));
    $("deleteFolderAllBtn").addEventListener("click", () => confirmDeleteFolder(false));

    // Full-window Drag & Drop (ignore internal Library card drags)
    window.addEventListener("dragenter", (e) => {
      if (state.draggingItemPath || !e.dataTransfer?.types?.includes("Files")) return;
      e.preventDefault();
      state.dragDepth += 1;
      $("dragOverlay").classList.remove("hidden");
    });
    window.addEventListener("dragover", (e) => {
      if (state.draggingItemPath || !e.dataTransfer?.types?.includes("Files")) return;
      e.preventDefault();
    });
    window.addEventListener("dragleave", () => {
      if (state.draggingItemPath) return;
      state.dragDepth = Math.max(0, state.dragDepth - 1);
      if (state.dragDepth === 0) {
        $("dragOverlay").classList.add("hidden");
      }
    });
    window.addEventListener("drop", (e) => {
      if (state.draggingItemPath || !e.dataTransfer?.files?.length) return;
      e.preventDefault();
      state.dragDepth = 0;
      $("dragOverlay").classList.add("hidden");
      if (state.activeNav === "emote") {
        uploadEmoteFile(e.dataTransfer.files[0]);
      } else {
        uploadFiles(e.dataTransfer.files, false);
      }
    });

    // Keyboard shortcuts
    document.addEventListener("keydown", (e) => {
      if (e.key === "Shift") state.shiftDown = true;
      if (e.key === "Escape") {
        if (!$("emoteLibraryModal").classList.contains("hidden")) {
          closeEmoteLibraryModal();
          return;
        }
        if (!$("discordTierModal").classList.contains("hidden")) {
          saveStartupDiscordTier("none");
          return;
        }
        if (!$("updateModal").classList.contains("hidden")) {
          closeUpdateModal();
          return;
        }
        if (!$("moveModal").classList.contains("hidden")) {
          closeMoveModal();
          return;
        }
        if (!$("trimModal").classList.contains("hidden")) {
          closeTrimModal();
          return;
        }
        if (!$("whatsNewModal").classList.contains("hidden")) {
          closeWhatsNewModal(true);
          return;
        }
        if (!$("tutorialModal").classList.contains("hidden")) {
          closeTutorialModal(true);
          return;
        }
        if (!$("deleteFolderModal").classList.contains("hidden")) {
          closeDeleteFolderModal();
          return;
        }
        if (!$("lightboxModal").classList.contains("hidden")) {
          closeLightbox();
          return;
        }
        if (!$("settingsModal").classList.contains("hidden")) {
          closeSettingsModal();
          return;
        }
        if (!$("newFolderForm").classList.contains("hidden")) {
          $("newFolderForm").classList.add("hidden");
          return;
        }
        if (state.activeNav === "emote" && state.emote.cropMode) {
          setEmoteCropMode(false);
          return;
        }
        if (state.cropMode) {
          setCropMode(false);
          return;
        }
        if (state.libSelectMode) {
          setSelectMode(false);
          return;
        }
        return;
      }
      const tag = document.activeElement?.tagName;
      const typing = tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT";
      if (!typing && !$("tutorialModal").classList.contains("hidden")) {
        if (e.key === "ArrowRight") {
          e.preventDefault();
          $("tutorialNextBtn").click();
          return;
        }
        if (e.key === "ArrowLeft" && state.tutorialStep > 0) {
          e.preventDefault();
          $("tutorialBackBtn").click();
          return;
        }
      }
      if (!typing && !$("lightboxModal").classList.contains("hidden") && (e.key === "ArrowLeft" || e.key === "ArrowRight")) {
        const items = state.libData?.items || [];
        const curIdx = items.findIndex((it) => it.rel_path === state.lightboxItem?.rel_path);
        if (curIdx >= 0 && items.length > 1) {
          e.preventDefault();
          const nextIdx = e.key === "ArrowRight"
            ? (curIdx + 1) % items.length
            : (curIdx - 1 + items.length) % items.length;
          openLightbox(items[nextIdx]);
        }
        return;
      }
      if (!typing && !$("trimModal").classList.contains("hidden")) {
        if (e.code === "Space") {
          e.preventDefault();
          $("trimPlayBtn").click();
          return;
        }
        if (e.code === "KeyI") {
          e.preventDefault();
          $("trimModalSetStartBtn").click();
          return;
        }
        if (e.code === "KeyO") {
          e.preventDefault();
          $("trimModalSetEndBtn").click();
          return;
        }
        if (e.key === "ArrowLeft" || e.key === "ArrowRight") {
          e.preventDefault();
          stopTrimPlayback();
          const step = e.shiftKey ? 5 : 1;
          const delta = e.key === "ArrowLeft" ? -step : step;
          showTrimFrame((state.trimPlayIdx || 0) + delta);
          return;
        }
      }
      if (!typing && !e.ctrlKey && !e.metaKey && !e.altKey) {
        const modalOpen = Boolean(document.querySelector(".modal-backdrop:not(.hidden)"));
        const activeTrim = !modalOpen && state.activeNav === "converter" && state.viewMode === "source" && mainTrimCtrl.isVisible()
          ? mainTrimCtrl
          : (!modalOpen && state.activeNav === "emote" && state.emote.viewTab === "preview" && !state.emote.cropMode && emoteTrimCtrl.isVisible()
            ? emoteTrimCtrl
            : null);
        if (activeTrim) {
          if (e.code === "Space") {
            e.preventDefault();
            activeTrim.togglePlay();
            return;
          }
          if (e.code === "KeyI") {
            e.preventDefault();
            activeTrim.markStart();
            return;
          }
          if (e.code === "KeyO") {
            e.preventDefault();
            activeTrim.markEnd();
            return;
          }
          if (e.key === "ArrowLeft" || e.key === "ArrowRight") {
            e.preventDefault();
            const step = e.shiftKey ? 0.5 : 0.1;
            activeTrim.nudgePlayhead(e.key === "ArrowLeft" ? -step : step);
            return;
          }
        }
      }
      if ((e.ctrlKey || e.metaKey) && e.key === "Enter") {
        if (state.activeNav === "converter" && state.app?.source) {
          e.preventDefault();
          handleConvert();
        } else if (state.activeNav === "emote" && state.emote.data?.source) {
          e.preventDefault();
          handleGenerateEmote();
        }
        return;
      }
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "s") {
        if (state.activeNav === "converter" && state.app?.output) {
          e.preventDefault();
          handleSaveAs();
        } else if (state.activeNav === "emote" && state.emote.data?.output) {
          e.preventDefault();
          handleEmoteSaveAs();
        }
      }
    });

    document.addEventListener("keyup", (e) => {
      if (e.key === "Shift") state.shiftDown = false;
    });
    window.addEventListener("blur", () => {
      state.shiftDown = false;
    });

    document.addEventListener("paste", (e) => {
      const tag = document.activeElement?.tagName;
      if (tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT") return;
      const text = e.clipboardData?.getData("text/plain")?.trim();
      if (!text || (!/^https?:\/\//i.test(text) && !/\.(com|org|net|io|tv|gg|be|me)\//i.test(text))) return;
      e.preventDefault();
      switchNav("converter");
      if (state.app?.source) {
        $("headerUrlInput").value = text;
        $("headerUrlInput").focus();
      } else {
        $("heroUrlInput").value = text;
        $("heroUrlInput").focus();
      }
      showToast("URL pasted — press Enter to fetch");
    });

    window.addEventListener("pywebviewready", () => {
      enableDesktopChrome();
      if (state.activeNav === "library") {
        $("openLibraryFolderBtn").classList.remove("hidden");
      }
    });
  }

  function selectStartupDiscordTierCard(tier) {
    state.startupSelectedTier = DISCORD_TIERS[tier] ? tier : "free";
    document.querySelectorAll("#discordTierCardList .tier-card").forEach((card) => {
      card.classList.toggle("selected", card.dataset.tier === state.startupSelectedTier);
    });
  }

  function openDiscordTierModal(defaultTier = "free") {
    selectStartupDiscordTierCard(defaultTier);
    $("discordTierModal").classList.remove("hidden");
  }

  async function saveStartupDiscordTier(tier) {
    const safeTier = DISCORD_TIERS[tier] ? tier : "none";
    $("discordTierModal").classList.add("hidden");
    await patchSettings({ discord_tier: safeTier, has_chosen_discord_tier: true });
    if (!$("targetToggle").checked) {
      state.activeDiscordTier = safeTier;
      renderLimitUI();
    }
    if (state.pendingPostTierStartup) {
      state.pendingPostTierStartup = false;
      continuePostTierStartup(state.app);
    }
  }

  function continuePostTierStartup(data) {
    if (!data) return;
    const settings = data.settings || {};
    const curVer = data.version || "1.0.0";
    if (!settings.has_seen_tutorial && !state.tutorialAutoShown) {
      state.tutorialAutoShown = true;
      if (!settings.last_seen_version) {
        patchSettings({ last_seen_version: curVer });
      }
      openTutorialModal();
    } else if (compareSemver(curVer, settings.last_seen_version || "0.0.0") > 0) {
      if (data.changelog?.has_features) {
        openWhatsNewModal();
      } else {
        patchSettings({ last_seen_version: curVer });
      }
    } else if (state.pendingUpdateModal) {
      state.pendingUpdateModal = false;
      openUpdateModal();
    }
  }

  // ---------------- Emote Maker (7TV Studio) ----------------

  function hydrateEmotePrefs(settings) {
    if (!settings) return;
    const enforce = settings.emote_enforce_7tv !== false;
    const maxDim = enforce ? 1000 : 4096;
    state.emote.enforce7tv = enforce;
    state.emote.width = Math.max(16, Math.min(maxDim, parseInt(settings.emote_width, 10) || 128));
    state.emote.height = Math.max(16, Math.min(maxDim, parseInt(settings.emote_height, 10) || 128));
    state.emote.fitMode = ["stretch", "contain", "cover"].includes(settings.emote_fit_mode)
      ? settings.emote_fit_mode
      : "stretch";
    state.emote.format = settings.emote_format === "gif" ? "gif" : "webp";
    state.emote.quality = Math.max(10, Math.min(100, parseInt(settings.emote_quality, 10) || 85));
    state.emote.prefsHydrated = true;

    $("emoteWidthInput").max = String(maxDim);
    $("emoteHeightInput").max = String(maxDim);
    $("emoteWidthInput").value = String(state.emote.width);
    $("emoteHeightInput").value = String(state.emote.height);
    $("emoteQualityRange").value = String(state.emote.quality);
    $("emoteQualityMeta").textContent = `Quality ${state.emote.quality}`;
    $("emoteEnforce7tvToggle").checked = enforce;
  }

  function persistEmotePrefs() {
    if (!state.emote.prefsHydrated) return;
    patchSettings({
      emote_width: state.emote.width,
      emote_height: state.emote.height,
      emote_fit_mode: state.emote.fitMode,
      emote_format: state.emote.format,
      emote_quality: state.emote.quality,
      emote_enforce_7tv: state.emote.enforce7tv,
    });
  }

  function updateEmoteGenerateButton() {
    const btn = $("emoteGenerateBtn");
    if (!btn || state.emote.busy) return;
    const hasOut = Boolean(state.emote.data?.output);
    btn.classList.remove("dirty", "is-done");
    if (!hasOut) {
      btn.textContent = "Make Emote";
    } else if (state.emote.dirty) {
      btn.textContent = "Remake Emote";
      btn.classList.add("dirty");
    } else {
      btn.textContent = "Emote Ready ✓";
      btn.classList.add("is-done");
    }
  }

  function markEmoteDirty(switchToPreview = true) {
    if (!state.emote.data?.output) return;
    state.emote.dirty = true;
    if (switchToPreview && state.emote.viewTab === "result") {
      state.emote.viewTab = "preview";
    }
    updateEmoteGenerateButton();
  }

  async function handleSendConverterToEmote() {
    if (!state.app?.source || state.app.source.kind === "sequence") return;
    try {
      const useOutput = state.viewMode === "output" && Boolean(state.app?.output);
      const data = await apiFetch("/api/emote/from-converter", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ use_output: useOutput }),
      });
      state.emote.data = data;
      state.emote.loaded = true;
      state.emote.viewTab = "preview";
      state.emote.customNameDirty = false;
      state.emote.dirty = false;
      state.emote.savedEmoteInfo = null;
      state.emote.panX = 0.5;
      state.emote.panY = 0.5;
      resetEmoteCrop(true);
      initEmoteTrimForSource(data.source || null);
      $("emoteError").classList.add("hidden");
      switchNav("emote");
      renderEmoteView();
      showToast("Sent to Emote Maker");
    } catch (err) {
      showToast(err.message);
    }
  }

  function getActiveEmoteCrop() {
    const src = state.emote.data?.source;
    if (!src || !state.emote.crop || isFullCrop(state.emote.crop, src)) return null;
    return state.emote.crop;
  }

  function updateEmoteCropIndicator() {
    const btn = $("emoteCropBtn");
    if (!btn) return;
    const hasCrop = Boolean(getActiveEmoteCrop());
    btn.classList.toggle("has-crop", hasCrop);
    btn.classList.toggle("active", Boolean(state.emote.cropMode));
    btn.setAttribute("aria-pressed", String(Boolean(state.emote.cropMode)));
    btn.title = hasCrop
      ? `Crop source (${state.emote.crop.w}×${state.emote.crop.h})`
      : "Crop source";
  }

  function syncEmoteCropInputs() {
    const src = state.emote.data?.source;
    if (!src) return;
    const c = state.emote.crop || { x: 0, y: 0, w: src.width, h: src.height };
    $("emoteCropXInput").value = String(c.x);
    $("emoteCropYInput").value = String(c.y);
    $("emoteCropWInput").value = String(c.w);
    $("emoteCropHInput").value = String(c.h);
    $("emoteCropXInput").max = String(Math.max(0, src.width - Math.min(16, src.width)));
    $("emoteCropYInput").max = String(Math.max(0, src.height - Math.min(16, src.height)));
    $("emoteCropWInput").max = String(src.width);
    $("emoteCropHInput").max = String(src.height);
  }

  function renderEmoteCropBox() {
    const src = state.emote.data?.source;
    const rect = state.emote.cropOverlayRect;
    if (!src || !rect || !state.emote.cropMode) return;
    const c = state.emote.crop || { x: 0, y: 0, w: src.width, h: src.height };
    const box = $("emoteCropBox");
    box.style.left = `${(c.x / src.width) * 100}%`;
    box.style.top = `${(c.y / src.height) * 100}%`;
    box.style.width = `${(c.w / src.width) * 100}%`;
    box.style.height = `${(c.h / src.height) * 100}%`;
    syncEmoteCropInputs();
  }

  function syncEmoteCropOverlayBounds() {
    const overlay = $("emoteCropOverlay");
    const src = state.emote.data?.source;
    if (!state.emote.cropMode || !src || state.activeNav !== "emote" || state.emote.viewTab !== "preview") {
      overlay.classList.add("hidden");
      return;
    }
    const canvas = $("emoteCanvas");
    const media = src.kind === "video" ? $("emoteCropSourceVideo") : $("emoteCropSourceImg");
    if (!media || media.classList.contains("hidden")) {
      overlay.classList.add("hidden");
      return;
    }
    const canvasRect = canvas.getBoundingClientRect();
    const mediaRect = media.getBoundingClientRect();
    if (mediaRect.width < 4 || mediaRect.height < 4) {
      overlay.classList.add("hidden");
      return;
    }
    const natW = src.kind === "video" ? (media.videoWidth || src.width) : (media.naturalWidth || src.width);
    const natH = src.kind === "video" ? (media.videoHeight || src.height) : (media.naturalHeight || src.height);
    if (!natW || !natH) {
      overlay.classList.add("hidden");
      return;
    }
    const mediaAspect = natW / natH;
    const boxAspect = mediaRect.width / mediaRect.height;
    let drawW = mediaRect.width;
    let drawH = mediaRect.height;
    let offX = 0;
    let offY = 0;
    if (boxAspect > mediaAspect) {
      drawW = mediaRect.height * mediaAspect;
      offX = (mediaRect.width - drawW) / 2;
    } else {
      drawH = mediaRect.width / mediaAspect;
      offY = (mediaRect.height - drawH) / 2;
    }
    const left = mediaRect.left - canvasRect.left + offX;
    const top = mediaRect.top - canvasRect.top + offY;
    overlay.style.left = `${left}px`;
    overlay.style.top = `${top}px`;
    overlay.style.width = `${drawW}px`;
    overlay.style.height = `${drawH}px`;
    overlay.classList.remove("hidden");
    state.emote.cropOverlayRect = { left, top, width: drawW, height: drawH };
    renderEmoteCropBox();
  }

  function setEmoteCropMode(enabled) {
    const src = state.emote.data?.source;
    const next = Boolean(enabled && src);
    if (next && state.emote.viewTab !== "preview") {
      state.emote.viewTab = "preview";
    }
    state.emote.cropMode = next;
    if (next && src && !state.emote.crop) {
      state.emote.crop = { x: 0, y: 0, w: src.width, h: src.height };
    }
    if (!next && getActiveEmoteCrop() === null) {
      state.emote.crop = null;
    }
    updateEmoteCropIndicator();
    renderEmoteView();
  }

  function applyEmoteCropAspectRatio(ratioStr) {
    const src = state.emote.data?.source;
    if (!src) return;
    if (!ratioStr) {
      state.emote.cropRatio = null;
      setActivePill($("emoteCropRatioPills"), (b) => b.dataset.ratio === "");
      return;
    }
    const [rw, rh] = ratioStr.split(":").map(Number);
    if (!rw || !rh) return;
    const ratio = rw / rh;
    state.emote.cropRatio = ratio;
    setActivePill($("emoteCropRatioPills"), (b) => b.dataset.ratio === ratioStr);
    const cur = state.emote.crop || { x: 0, y: 0, w: src.width, h: src.height };
    const cx = cur.x + cur.w / 2;
    const cy = cur.y + cur.h / 2;
    let w = cur.w;
    let h = w / ratio;
    if (h > src.height) { h = src.height; w = h * ratio; }
    if (w > src.width) { w = src.width; h = w / ratio; }
    state.emote.crop = normalizeCropRect({ x: cx - w / 2, y: cy - h / 2, w, h }, src);
    renderEmoteCropBox();
    updateEmoteCropIndicator();
    markEmoteDirty(false);
  }

  function resetEmoteCrop(clearMode = false) {
    const src = state.emote.data?.source;
    state.emote.cropRatio = null;
    setActivePill($("emoteCropRatioPills"), (b) => b.dataset.ratio === "");
    state.emote.crop = (src && state.emote.cropMode && !clearMode)
      ? { x: 0, y: 0, w: src.width, h: src.height }
      : null;
    state.emote.cropDrag = null;
    state.emote.cropOverlayRect = null;
    if (clearMode) {
      state.emote.cropMode = false;
      $("emoteCropBar").classList.add("hidden");
      $("emoteCropOverlay").classList.add("hidden");
    } else if (state.emote.cropMode) {
      renderEmoteCropBox();
    }
    updateEmoteCropIndicator();
    if (!clearMode) {
      markEmoteDirty(false);
      renderEmoteView();
    }
  }

  function setMediaSrcIfChanged(el, url) {
    if (!el) return;
    if (el.getAttribute("data-src") !== url) {
      el.setAttribute("data-src", url);
      el.src = url;
    }
  }

  function computeCoverPanCrop(src, baseCrop, targetW, targetH, panX, panY) {
    const base = baseCrop || { x: 0, y: 0, w: src.width, h: src.height };
    const baseAspect = base.w / base.h;
    const targetAspect = targetW / targetH;
    let visW = base.w;
    let visH = base.h;
    let offX = 0;
    let offY = 0;
    if (baseAspect > targetAspect) {
      visW = Math.max(Math.min(16, base.w), Math.min(base.w, Math.round(base.h * targetAspect)));
      offX = Math.round((base.w - visW) * Math.max(0, Math.min(1, panX)));
    } else {
      visH = Math.max(Math.min(16, base.h), Math.min(base.h, Math.round(base.w / targetAspect)));
      offY = Math.round((base.h - visH) * Math.max(0, Math.min(1, panY)));
    }
    return normalizeCropRect({ x: base.x + offX, y: base.y + offY, w: visW, h: visH }, src);
  }

  function applyMediaCropTransform(mediaEl, srcW, srcH, crop, boxW, boxH, fitMode) {
    if (!mediaEl) return;
    const cssFit = fitMode === "stretch" ? "fill" : (fitMode === "cover" ? "cover" : "contain");
    if (!crop || !srcW || !srcH || !boxW || !boxH) {
      mediaEl.style.position = "";
      mediaEl.style.left = "";
      mediaEl.style.top = "";
      mediaEl.style.width = "100%";
      mediaEl.style.height = "100%";
      mediaEl.style.objectFit = cssFit;
      return;
    }
    let subW = boxW;
    let subH = boxH;
    let subL = 0;
    let subT = 0;
    const cropAspect = crop.w / crop.h;
    const boxAspect = boxW / boxH;
    if (fitMode === "contain") {
      if (boxAspect > cropAspect) {
        subH = boxH;
        subW = subH * cropAspect;
        subL = (boxW - subW) / 2;
      } else {
        subW = boxW;
        subH = subW / cropAspect;
        subT = (boxH - subH) / 2;
      }
    } else if (fitMode === "cover") {
      if (boxAspect > cropAspect) {
        subW = boxW;
        subH = subW / cropAspect;
        subT = (boxH - subH) / 2;
      } else {
        subH = boxH;
        subW = subH * cropAspect;
        subL = (boxW - subW) / 2;
      }
    }
    mediaEl.style.position = "absolute";
    mediaEl.style.width = `${(srcW / crop.w) * subW}px`;
    mediaEl.style.height = `${(srcH / crop.h) * subH}px`;
    mediaEl.style.left = `${subL - (crop.x / crop.w) * subW}px`;
    mediaEl.style.top = `${subT - (crop.y / crop.h) * subH}px`;
    mediaEl.style.objectFit = "fill";
  }

  function updateEmoteTrimFill() {
    emoteTrimCtrl.updateVisuals();
  }

  function initEmoteTrimForSource(src) {
    const isVideo = src?.kind === "video";
    const isAnimImg = (src?.kind === "gif" || src?.kind === "webp") && src?.is_animated;
    if ((isVideo || isAnimImg) && src.duration && src.duration > 0.2) {
      const dur = Number(src.duration.toFixed(2));
      state.emote.trimEligible = true;
      state.emote.trimStart = 0;
      state.emote.trimEnd = dur;
      emoteTrimCtrl.configure(dur, isVideo ? "video" : "anim");
    } else {
      state.emote.trimEligible = false;
      state.emote.trimStart = 0;
      state.emote.trimEnd = 0;
      $("emoteTrimBar").classList.add("hidden");
      emoteTrimCtrl.configure(0, "none");
    }
  }

  function updateEmote7tvFramesBadge() {
    const framesBadge = $("badge7tvFrames");
    if (!framesBadge) return;
    const src = state.emote.data?.source || null;
    const out = state.emote.data?.output || null;
    framesBadge.classList.remove("pass", "warn");
    if (!src && !out) {
      framesBadge.textContent = "≤ 1000f";
      return;
    }
    let frames;
    if (out && state.emote.viewTab === "result") {
      frames = out.frame_count || 1;
    } else if (src && state.emote.trimEligible && src.duration && src.duration > 0) {
      const clipDur = Math.max(0.1, state.emote.trimEnd - state.emote.trimStart);
      frames = Math.max(1, Math.round((src.frame_count || 1) * (clipDur / src.duration)));
    } else {
      frames = (out || src).frame_count || 1;
    }
    const framesOk = frames <= 1000;
    framesBadge.textContent = framesOk ? `${frames}f ✓` : `${frames}f > 1000`;
    framesBadge.classList.add(framesOk ? "pass" : "warn");
  }

  async function loadEmoteState() {
    try {
      const data = await apiFetch("/api/emote/state");
      state.emote.data = data;
      state.emote.loaded = true;
      initEmoteTrimForSource(data.source || null);
      renderEmoteView();
    } catch (err) {
      showToast(`Emote Maker error: ${err.message}`);
    }
  }

  async function handleEmoteOpenFile() {
    if (hasBridge() && typeof window.pywebview.api.open_files === "function") {
      try {
        const paths = await window.pywebview.api.open_files();
        if (!paths || !paths.length) return;
        const data = await apiFetch("/api/emote/load-local", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ path: paths[0] }),
        });
        state.emote.data = data;
        state.emote.loaded = true;
        state.emote.viewTab = "preview";
        state.emote.customNameDirty = false;
        state.emote.savedEmoteInfo = null;
        state.emote.panX = 0.5;
        state.emote.panY = 0.5;
        resetEmoteCrop(true);
        initEmoteTrimForSource(data.source || null);
        renderEmoteView();
        return;
      } catch (_err) {
        // Fallback to browser file input
      }
    }
    $("emoteFileInput").click();
  }

  async function uploadEmoteFile(file) {
    if (!file) return;
    const form = new FormData();
    form.append("files", file);
    try {
      const data = await apiFetch("/api/emote/upload", { method: "POST", body: form });
      state.emote.data = data;
      state.emote.loaded = true;
      state.emote.viewTab = "preview";
      state.emote.customNameDirty = false;
      state.emote.savedEmoteInfo = null;
      state.emote.panX = 0.5;
      state.emote.panY = 0.5;
      resetEmoteCrop(true);
      initEmoteTrimForSource(data.source || null);
      $("emoteError").classList.add("hidden");
      renderEmoteView();
    } catch (err) {
      showToast(err.message);
    }
  }

  async function loadEmoteFromLibrary(relPath) {
    try {
      const data = await apiFetch("/api/emote/from-library", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ rel_path: relPath }),
      });
      state.emote.data = data;
      state.emote.loaded = true;
      state.emote.viewTab = "preview";
      state.emote.customNameDirty = false;
      state.emote.savedEmoteInfo = null;
      state.emote.panX = 0.5;
      state.emote.panY = 0.5;
      resetEmoteCrop(true);
      initEmoteTrimForSource(data.source || null);
      $("emoteError").classList.add("hidden");
      closeEmoteLibraryModal();
      switchNav("emote");
      renderEmoteView();
      showToast("Loaded into Emote Maker");
    } catch (err) {
      showToast(err.message);
    }
  }

  async function openEmoteLibraryModal() {
    $("emoteLibSearchInput").value = "";
    $("emoteLibraryModal").classList.remove("hidden");
    try {
      const res = await apiFetch("/api/library?folder=__all__&sort=newest&include_emotes=1");
      state.emote.libItems = res.items || [];
      renderEmoteLibGrid();
    } catch (err) {
      showToast(err.message);
    }
  }

  function closeEmoteLibraryModal() {
    $("emoteLibraryModal").classList.add("hidden");
    $("emoteLibGrid").innerHTML = "";
  }

  function renderEmoteLibGrid() {
    const q = ($("emoteLibSearchInput").value || "").trim().toLowerCase();
    const items = (state.emote.libItems || []).filter((it) =>
      !q || it.name.toLowerCase().includes(q) || (it.folder || "").toLowerCase().includes(q)
    );
    const grid = $("emoteLibGrid");
    const empty = $("emoteLibEmpty");
    grid.innerHTML = "";
    if (!items.length) {
      empty.classList.remove("hidden");
      return;
    }
    empty.classList.add("hidden");
    const hoverPlay = state.app?.settings?.library_hover_play !== false;
    items.forEach((it) => {
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "emote-lib-card";
      const thumbWrap = document.createElement("div");
      thumbWrap.className = "emote-lib-thumb-wrap";
      const img = document.createElement("img");
      img.className = "emote-lib-thumb";
      img.loading = "lazy";
      img.alt = it.name;
      const cacheBust = it.modified_at ? Math.round(it.modified_at * 1000) : Date.now();
      const isAnimated = (it.frame_count || 1) > 1;
      const animUrl = `/media/library/${encodeRelPath(it.rel_path)}?t=${cacheBust}`;
      if (isAnimated && hoverPlay) {
        const staticUrl = `/media/library-frame/0?rel_path=${encodeURIComponent(it.rel_path)}&thumb=card&t=${cacheBust}`;
        let playing = false;
        img.src = staticUrl;
        const playBadge = document.createElement("span");
        playBadge.className = "lib-anim-badge";
        playBadge.textContent = "▶";
        thumbWrap.append(img, playBadge);
        const startPlay = () => {
          if (playing) return;
          playing = true;
          img.src = animUrl;
          btn.classList.add("is-playing");
        };
        const stopPlay = () => {
          if (!playing || btn.matches(":hover") || document.activeElement === btn) return;
          playing = false;
          img.src = staticUrl;
          btn.classList.remove("is-playing");
        };
        btn.addEventListener("mouseenter", startPlay);
        btn.addEventListener("focus", startPlay);
        btn.addEventListener("mouseleave", stopPlay);
        btn.addEventListener("blur", stopPlay);
      } else {
        img.src = animUrl;
        thumbWrap.appendChild(img);
      }
      const name = document.createElement("span");
      name.className = "emote-lib-name";
      name.textContent = it.name;
      btn.append(thumbWrap, name);
      btn.addEventListener("click", () => loadEmoteFromLibrary(it.rel_path));
      grid.appendChild(btn);
    });
  }

  function renderEmoteView() {
    const data = state.emote.data;
    const src = data?.source || null;
    const out = data?.output || null;
    const hasSrc = Boolean(src);
    const hasOut = Boolean(out);

    $("emoteEmptyState").classList.toggle("hidden", hasSrc);
    $("emotePreviewStage").classList.toggle("hidden", !hasSrc);
    $("emoteCropBtn").classList.toggle("hidden", !hasSrc);
    $("emoteGenerateBtn").disabled = !hasSrc || state.emote.busy;
    $("emoteTabResult").disabled = !hasOut;
    if (!hasOut && state.emote.viewTab === "result") {
      state.emote.viewTab = "preview";
    }
    $("emoteTabPreview").classList.toggle("active", state.emote.viewTab === "preview");
    $("emoteTabResult").classList.toggle("active", state.emote.viewTab === "result");
    updateEmoteCropIndicator();
    updateEmoteGenerateButton();

    // Inspector UI sync
    const w = state.emote.width;
    const h = state.emote.height;
    $("emoteDimBadge").textContent = `${w}×${h}`;
    document.querySelectorAll("#emotePresetGrid .emote-preset-card").forEach((card) => {
      const cw = parseInt(card.dataset.w, 10);
      const ch = parseInt(card.dataset.h, 10);
      card.classList.toggle("active", cw === w && ch === h);
    });
    setActiveSeg($("emoteFitModeSeg"), (b) => b.dataset.fit === state.emote.fitMode);
    const fitHints = {
      stretch: "Forces image or animation to exact width × height.",
      contain: "Fits inside box and pads with transparency.",
      cover: "Drag the preview to reposition the crop (double-click to center).",
    };
    $("emoteFitHint").textContent = fitHints[state.emote.fitMode] || fitHints.stretch;
    setActiveSeg($("emoteFormatSeg"), (b) => b.dataset.format === state.emote.format);
    $("emoteExtLabel").textContent = state.emote.format === "gif" ? ".gif" : ".webp";

    // Stats & 7TV compliance badges
    const activeCrop = getActiveEmoteCrop();
    if (src) {
      const dimTxt = activeCrop
        ? `${src.width}×${src.height} → ${activeCrop.w}×${activeCrop.h}`
        : `${src.width}×${src.height}`;
      const statParts = [dimTxt];
      if (src.fps) statParts.push(`${Number(src.fps).toFixed(src.fps % 1 === 0 ? 0 : 1)} fps`);
      if (src.duration) statParts.push(`${Number(src.duration).toFixed(1)}s`);
      statParts.push(formatBytes(src.file_size));
      $("emoteSourceStats").textContent = statParts.join(" · ");
    } else {
      $("emoteSourceStats").textContent = "—";
    }
    $("emoteCompareArrow").classList.toggle("hidden", !hasOut);
    $("emoteOutputCompareItem").classList.toggle("hidden", !hasOut);
    $("emoteSaveActions").classList.toggle("hidden", !hasOut);
    const emoteStatusBar = $("emoteSaveStatusBar");
    if (emoteStatusBar) {
      if (hasOut && state.emote.savedEmoteInfo) {
        $("emoteSaveStatusText").textContent = state.emote.savedEmoteInfo.label;
        emoteStatusBar.classList.toggle("stale", Boolean(state.emote.dirty));
        emoteStatusBar.classList.remove("hidden");
      } else {
        emoteStatusBar.classList.add("hidden");
      }
    }
    if (out) {
      $("emoteOutputStats").textContent = `${out.width}×${out.height} · ${formatBytes(out.file_size)} · ${out.frame_count}f`;
      if (!state.emote.customNameDirty) {
        $("emoteNameInput").value = (data.suggested_name || "emote.webp").replace(/\.(webp|gif)$/i, "");
      }
    }

    const sizeBadge = $("badge7tvSize");
    const resBadge = $("badge7tvRes");
    const framesBadge = $("badge7tvFrames");
    const ref = out || src;
    [sizeBadge, resBadge, framesBadge].forEach((b) => b.classList.remove("pass", "warn"));
    if (ref) {
      const sizeOk = ref.file_size <= 7 * 1024 * 1024;
      sizeBadge.textContent = sizeOk ? "≤ 7 MB ✓" : `${formatBytes(ref.file_size)} > 7 MB`;
      sizeBadge.classList.add(sizeOk ? "pass" : "warn");

      const checkW = out ? out.width : w;
      const checkH = out ? out.height : h;
      const resOk = checkW <= 1000 && checkH <= 1000;
      resBadge.textContent = resOk ? `${checkW}×${checkH} ✓` : `${checkW}×${checkH} > 1000`;
      resBadge.classList.add(resOk ? "pass" : "warn");

      updateEmote7tvFramesBadge();
    } else {
      sizeBadge.textContent = "≤ 7 MB";
      resBadge.textContent = "≤ 1000×1000";
      framesBadge.textContent = "≤ 1000f";
    }

    if (!hasSrc) return;

    const cropSourceImg = $("emoteCropSourceImg");
    const cropSourceVideo = $("emoteCropSourceVideo");
    const cropOverlay = $("emoteCropOverlay");
    const cropBar = $("emoteCropBar");
    const box = $("emoteLiveBox");
    const pImg = $("emotePreviewImg");
    const pVid = $("emotePreviewVideo");
    const rImg = $("emoteResultImg");

    if (state.emote.cropMode && state.emote.viewTab === "preview") {
      box.classList.add("hidden");
      pVid.pause();
      cropBar.classList.remove("hidden");
      $("emoteTrimBar").classList.add("hidden");
      $("emoteChatPreview").classList.add("hidden");
      if (src.kind === "video") {
        cropSourceImg.classList.add("hidden");
        if (cropSourceVideo.getAttribute("data-src") !== data.source_url) {
          cropSourceVideo.setAttribute("data-src", data.source_url);
          cropSourceVideo.src = data.source_url;
        }
        cropSourceVideo.classList.remove("hidden");
        cropSourceVideo.play().catch(() => {});
      } else {
        cropSourceVideo.pause();
        cropSourceVideo.classList.add("hidden");
        setMediaSrcIfChanged(cropSourceImg, data.source_url);
        cropSourceImg.classList.remove("hidden");
      }
      requestAnimationFrame(() => syncEmoteCropOverlayBounds());
      return;
    }

    cropSourceVideo.pause();
    cropSourceVideo.classList.add("hidden");
    cropSourceImg.classList.add("hidden");
    cropOverlay.classList.add("hidden");
    cropBar.classList.add("hidden");
    box.classList.remove("hidden");
    $("emoteTrimBar").classList.toggle(
      "hidden",
      !(state.emote.trimEligible && state.emote.viewTab === "preview")
    );
    if (state.emote.trimEligible && state.emote.viewTab === "preview") {
      emoteTrimCtrl.ensureRaf();
    } else {
      emoteTrimCtrl.pauseAnimTick();
    }

    // Live preview box scaled nicely to target W/H aspect ratio
    const canvasRect = $("emoteCanvas").getBoundingClientRect();
    const maxW = Math.max(240, (canvasRect.width || 620) - 48);
    const maxH = Math.max(160, (canvasRect.height || 340) - 48);
    const scale = Math.min(maxW / w, maxH / h, 2.2);
    const boxW = Math.max(48, Math.round(w * scale));
    const boxH = Math.max(48, Math.round(h * scale));
    box.style.width = `${boxW}px`;
    box.style.height = `${boxH}px`;

    const canPan = state.emote.fitMode === "cover" && state.emote.viewTab === "preview" && !state.emote.cropMode;
    const isOffCenter = Math.abs(state.emote.panX - 0.5) > 0.01 || Math.abs(state.emote.panY - 0.5) > 0.01;
    box.classList.toggle("is-pannable", canPan);
    $("emotePanHint").classList.toggle("hidden", !canPan);
    $("emotePanResetBtn").classList.toggle("hidden", !(canPan && isOffCenter));

    const previewCrop = state.emote.fitMode === "cover"
      ? computeCoverPanCrop(src, activeCrop, w, h, state.emote.panX, state.emote.panY)
      : activeCrop;
    const previewFit = state.emote.fitMode === "cover" ? "stretch" : state.emote.fitMode;

    if (state.emote.viewTab === "result" && hasOut) {
      pVid.pause();
      pVid.classList.add("hidden");
      pImg.classList.add("hidden");
      applyMediaCropTransform(rImg, src.width, src.height, null, boxW, boxH, "stretch");
      setMediaSrcIfChanged(rImg, data.output_url);
      rImg.classList.remove("hidden");
    } else if (src.kind === "video") {
      rImg.classList.add("hidden");
      pImg.classList.add("hidden");
      setMediaSrcIfChanged(pVid, data.source_url);
      applyMediaCropTransform(pVid, src.width, src.height, previewCrop, boxW, boxH, previewFit);
      pVid.classList.remove("hidden");
      if (!emoteTrimCtrl.isVideoPausedByUser()) {
        pVid.play().catch(() => {});
      }
    } else {
      pVid.pause();
      pVid.classList.add("hidden");
      rImg.classList.add("hidden");
      applyMediaCropTransform(pImg, src.width, src.height, previewCrop, boxW, boxH, previewFit);
      const emoteSrcUrl = emoteTrimCtrl.isAnimScrubbing()
        ? emoteTrimCtrl.getAnimFrameUrl()
        : data.source_url;
      setMediaSrcIfChanged(pImg, emoteSrcUrl);
      pImg.classList.remove("hidden");
    }

    // 7TV Chat Size Preview Strip (1x=32px height, 2x=64px height, 4x=84px visual height)
    const showingResult = state.emote.viewTab === "result" && hasOut;
    const chatSrc = showingResult
      ? data.output_url
      : (src.kind !== "video" ? data.source_url : (hasOut ? data.output_url : ""));
    const ratio = w / h;
    [
      ["emoteChatFrame1x", "emoteChat1x", 32],
      ["emoteChatFrame2x", "emoteChat2x", 64],
      ["emoteChatFrame4x", "emoteChat4x", 84],
    ].forEach(([frameId, imgId, dispH]) => {
      const frameEl = $(frameId);
      const el = $(imgId);
      if (!chatSrc) {
        frameEl.style.display = "none";
        return;
      }
      const frameW = Math.round(dispH * ratio);
      frameEl.style.display = "block";
      frameEl.style.width = `${frameW}px`;
      frameEl.style.height = `${dispH}px`;
      const useRawCrop = !showingResult && src.kind !== "video" ? previewCrop : null;
      const useFit = showingResult || src.kind === "video" ? "stretch" : previewFit;
      applyMediaCropTransform(el, src.width, src.height, useRawCrop, frameW, dispH, useFit);
      setMediaSrcIfChanged(el, chatSrc);
    });
    $("emoteChatPreview").classList.toggle("hidden", !chatSrc);
  }

  async function handleGenerateEmote() {
    if (!state.emote.data?.source || state.emote.busy) return;
    if (state.emote.cropMode) setEmoteCropMode(false);
    state.emote.busy = true;
    $("emoteGenerateBtn").disabled = true;
    $("emoteError").classList.add("hidden");
    $("emoteProgress").classList.remove("hidden");
    $("emoteProgressFill").style.width = "10%";
    $("emoteStatusText").textContent = `Making ${state.emote.width}×${state.emote.height} emote...`;

    try {
      const payload = {
        width: state.emote.width,
        height: state.emote.height,
        keep_aspect: false,
        fit_mode: state.emote.fitMode,
        output_format: state.emote.format,
        quality: state.emote.quality,
        effort: 5,
        auto_downscale: false,
        target_kb: state.emote.enforce7tv ? 6900 : null,
        target_label: state.emote.enforce7tv ? "7 MB (7TV)" : "",
        max_frames: state.emote.enforce7tv ? 1000 : null,
        save_name: state.emote.customNameDirty ? ($("emoteNameInput").value || "").trim() : "",
      };
      const src = state.emote.data.source;
      if (state.emote.fitMode === "cover") {
        const effCrop = computeCoverPanCrop(
          src,
          getActiveEmoteCrop(),
          state.emote.width,
          state.emote.height,
          state.emote.panX,
          state.emote.panY
        );
        payload.fit_mode = "stretch";
        payload.crop_x = effCrop.x;
        payload.crop_y = effCrop.y;
        payload.crop_w = effCrop.w;
        payload.crop_h = effCrop.h;
      } else {
        const crop = getActiveEmoteCrop();
        if (crop) {
          payload.crop_x = crop.x;
          payload.crop_y = crop.y;
          payload.crop_w = crop.w;
          payload.crop_h = crop.h;
        }
      }
      if (state.emote.trimEligible) {
        if (state.emote.trimStart > 0) payload.start_time = state.emote.trimStart;
        if (src.duration && state.emote.trimEnd > 0 && state.emote.trimEnd < src.duration - 0.05) {
          payload.end_time = state.emote.trimEnd;
        }
      }
      const { job_id } = await apiFetch("/api/emote/generate", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload),
      });
      const updated = await pollJob(job_id, (pct, msg) => {
        $("emoteProgressFill").style.width = `${Math.max(10, Math.min(100, pct))}%`;
        $("emoteStatusText").textContent = msg || "Encoding emote...";
      });
      state.emote.data = updated;
      state.emote.viewTab = "result";
      state.emote.dirty = false;
      if (updated.app_state) {
        state.app = updated.app_state;
        syncSettingsUI(updated.app_state);
      }
      if (updated.auto_saved) {
        state.emote.savedEmoteInfo = {
          label: "Auto-saved to Emotes",
          item: updated.auto_saved.item,
        };
      } else {
        state.emote.savedEmoteInfo = null;
      }
      $("emoteProgress").classList.add("hidden");
      renderEmoteView();
      if (updated.auto_saved) {
        showToast(
          `Emote ready & saved to Emotes · ${updated.output.width}×${updated.output.height}`,
          "View",
          () => {
            state.libFolder = "Emotes";
            switchNav("library");
          }
        );
      } else {
        showToast(`Emote ready · ${updated.output.width}×${updated.output.height} · ${formatBytes(updated.output.file_size)}`);
      }
    } catch (err) {
      $("emoteProgress").classList.add("hidden");
      $("emoteError").textContent = err.message;
      $("emoteError").classList.remove("hidden");
    } finally {
      state.emote.busy = false;
      $("emoteGenerateBtn").disabled = !state.emote.data?.source;
    }
  }

  async function handleEmoteCopy() {
    if (!state.emote.data?.output) return;
    const btn = $("emoteCopyBtn");
    try {
      await apiFetch("/api/emote/copy", { method: "POST" });
      if (btn) {
        const orig = btn.textContent;
        btn.textContent = "Copied!";
        btn.classList.add("copied");
        setTimeout(() => {
          btn.textContent = orig;
          btn.classList.remove("copied");
        }, 1400);
      }
      showToast("Emote copied to clipboard");
    } catch (err) {
      showToast(`Copy failed: ${err.message}`);
    }
  }

  async function handleEmoteSaveToLibrary() {
    if (!state.emote.data?.output) return;
    const rawName = ($("emoteNameInput").value || "").trim() || "emote";
    try {
      const res = await apiFetch("/api/emote/save-library", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ filename: rawName, folder: "Emotes" }),
      });
      if (res.state) {
        state.app = res.state;
        syncSettingsUI(res.state);
      }
      state.emote.savedEmoteInfo = {
        label: "Saved copy to Emotes",
        item: res.item,
      };
      renderEmoteView();
      showToast(`Saved ${res.item.name} to Emotes`, "View", () => {
        state.libFolder = "Emotes";
        switchNav("library");
      });
    } catch (err) {
      showToast(err.message);
    }
  }

  async function handleEmoteSaveAs() {
    const out = state.emote.data?.output;
    if (!out) return;
    const ext = out.output_format === "gif" ? ".gif" : ".webp";
    const stem = ($("emoteNameInput").value || "").trim().replace(/\.(webp|gif)$/i, "") || "emote";
    const suggested = `${stem}${ext}`;
    if (hasBridge() && typeof window.pywebview.api.save_emote_output === "function") {
      try {
        const res = await window.pywebview.api.save_emote_output(suggested);
        if (res?.cancelled) return;
        if (res?.error) {
          showToast(res.error);
          return;
        }
        showToast("Emote saved", "Show in Folder", () => window.pywebview.api.reveal_in_explorer(res.saved_path));
      } catch (err) {
        showToast(err?.message || "Could not save emote.");
      }
    } else {
      const a = document.createElement("a");
      a.href = `/media/emote/output?download=1&name=${encodeURIComponent(suggested)}&v=${state.emote.data.output_version}`;
      a.download = suggested;
      document.body.appendChild(a);
      a.click();
      a.remove();
      showToast("Download started");
    }
  }

  async function init() {
    wireEvents();
    try {
      const data = await apiFetch("/api/state");
      hydrateEmotePrefs(data.settings);
      renderApp(data);
      const settings = data.settings || {};
      if (!settings.has_chosen_discord_tier) {
        state.pendingPostTierStartup = true;
        openDiscordTierModal("free");
      } else {
        continuePostTierStartup(data);
      }
      if (data.github_repo && data.settings?.check_updates_on_startup !== false && !state.updateCheckedSilent) {
        state.updateCheckedSilent = true;
        handleCheckUpdates(true, true);
      }
    } catch (err) {
      showToast(`Failed to initialize: ${err.message}`);
    }
  }

  init();
})();
