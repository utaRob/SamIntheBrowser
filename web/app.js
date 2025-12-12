(() => {
  const statusEl = document.getElementById("status");
  const programFileInput = document.getElementById("programFile");
  const openButton = document.getElementById("openButton");
  const runButton = document.getElementById("runButton");
  const captureButton = document.getElementById("captureButton");
  const stepButton = document.getElementById("stepButton");
  const stopButton = document.getElementById("stopButton");
  const resetButton = document.getElementById("resetButton");
  const delayInput = document.getElementById("delayInput");
  const programList = document.getElementById("programList");
  const registerTable = document.getElementById("registerTable");
  const stackTable = document.getElementById("stackTable");
  const heapContent = document.getElementById("heapContent");
  const consoleOutput = document.getElementById("consoleOutput");
  const capturePanel = document.getElementById("capturePanel");
  const captureMeta = document.getElementById("captureMeta");
  const captureList = document.getElementById("captureList");
  const captureSummary = document.getElementById("captureSummary");
  const captureRegisters = document.getElementById("captureRegisters");
  const captureStack = document.getElementById("captureStack");
  const captureCollapseButton = document.getElementById(
    "captureCollapseButton"
  );
  const captureExpandButton = document.getElementById("captureExpandButton");
  const captureDragHandle = document.getElementById("captureDragHandle");
  const scratchpadInput = document.getElementById("scratchpadInput");
  const scratchpadRunButton = document.getElementById("scratchpadRunButton");
  const scratchpadClearButton = document.getElementById(
    "scratchpadClearButton"
  );
  const scratchpadToggleButton = document.getElementById(
    "scratchpadToggleButton"
  );
  const scratchpadSection = document.getElementById("scratchpadSection");

  let sessionId = null;
  let pollTimer = null;
  let refreshing = false;
  const instructionLookup = new Map();
  const REGISTER_NAMES = ["PC", "SP", "FBR", "HALT"];
  let captureData = null;
  let captureSelectedIndex = -1;
  let captureLoading = false;
  let lastCaptureStatus = null;
  let capturePanelDragged = false;
  let capturePanelCollapsed = false;
  let captureDragPointerId = null;
  let captureDragOffsetX = 0;
  let captureDragOffsetY = 0;
  let latestConsoleLines = [];
  const extraConsoleMessages = [];
  let captureCollapsePreference = false;

  openButton.addEventListener("click", promptOpen);
  programFileInput.addEventListener("change", handleFileSelection);
  runButton.addEventListener("click", () => executeRun(false));
  captureButton.addEventListener("click", () => executeRun(true));
  stepButton.addEventListener("click", handleStep);
  stopButton.addEventListener("click", handleStop);
  resetButton.addEventListener("click", handleReset);
  delayInput.addEventListener("change", handleDelayChange);
  programList.addEventListener("click", handleProgramClick);
  captureList.addEventListener("click", handleCaptureSelection);
  if (captureCollapseButton)
    captureCollapseButton.addEventListener("click", () =>
      setCapturePanelCollapsed(true)
    );
  if (captureExpandButton)
    captureExpandButton.addEventListener("click", () =>
      setCapturePanelCollapsed(false)
    );
  if (captureDragHandle) {
    captureDragHandle.addEventListener("pointerdown", startCaptureDrag);
    captureDragHandle.addEventListener("lostpointercapture", cancelCaptureDrag);
  }
  if (scratchpadRunButton)
    scratchpadRunButton.addEventListener("click", () =>
      handleScratchpadLoad(true)
    );
  if (scratchpadClearButton)
    scratchpadClearButton.addEventListener("click", clearScratchpad);
  if (scratchpadToggleButton)
    scratchpadToggleButton.addEventListener("click", toggleScratchpad);
  window.addEventListener("resize", clampCapturePanelToViewport);
  window.addEventListener("pointercancel", cancelCaptureDrag);

  updateScratchpadToggleLabel();
  setCapturePanelCollapsed(false);

  async function init() {
    clearCaptureData("No capture data.");
    setStatus("Starting…");
    try {
      const response = await api("/api/session", "POST");
      sessionId = response.sessionId;
      setStatus("Ready");
      await refreshState();
      pollTimer = window.setInterval(refreshState, 750);
    } catch (err) {
      setStatus(`Startup error: ${err.message}`);
    }
  }

  function promptOpen() {
    if (!sessionId) return;
    programFileInput.value = "";
    programFileInput.click();
  }

  async function handleFileSelection(event) {
    if (!sessionId) return;
    const fileList = event.target.files;
    if (!fileList || !fileList.length) return;
    const file = fileList[0];
    try {
      const text = await file.text();
      await api(`/api/session/${sessionId}/program`, "POST", {
        source: text,
        filename: file.name,
      });
      setStatus(`Loaded ${file.name}`);
      await refreshState(true);
      clearConsole(true);
      clearCaptureData("No capture data.");
    } catch (err) {
      setStatus(`Load failed: ${err.message}`);
    }
  }

  async function executeRun(capture) {
    if (!sessionId) return;
    try {
      clearConsole();
      clearCaptureData("No capture data.");
      await api(`/api/session/${sessionId}/reset`, "POST");
      await refreshState(true);
      if (capture) clearCaptureData("Capturing…", { visible: true });
      await api(`/api/session/${sessionId}/run`, "POST", { capture });
      setStatus(capture ? "Capturing…" : "Running…");
      await refreshState(true);
    } catch (err) {
      setStatus(`Run failed: ${err.message}`);
    }
  }

  async function handleStep() {
    if (!sessionId) return;
    try {
      clearConsole();
      await api(`/api/session/${sessionId}/step`, "POST");
      await refreshState(true);
    } catch (err) {
      setStatus(`Step failed: ${err.message}`);
    }
  }

  async function handleStop() {
    if (!sessionId) return;
    try {
      clearConsole();
      await api(`/api/session/${sessionId}/stop`, "POST");
      await refreshState(true);
    } catch (err) {
      setStatus(`Stop failed: ${err.message}`);
    }
  }

  async function handleReset() {
    if (!sessionId) return;
    try {
      clearConsole();
      await api(`/api/session/${sessionId}/reset`, "POST");
      setStatus("Reset completed.");
      await refreshState(true);
      clearCaptureData("No capture data.");
    } catch (err) {
      setStatus(`Reset failed: ${err.message}`);
    }
  }

  async function handleDelayChange() {
    if (!sessionId) return;
    const value = parseInt(delayInput.value, 10);
    if (Number.isNaN(value) || value < 0) {
      delayInput.value = "0";
      return;
    }
    try {
      clearConsole(true);
      await api(`/api/session/${sessionId}/speed`, "POST", { delay: value });
      setStatus("Execution delay updated.");
    } catch (err) {
      setStatus(`Delay update failed: ${err.message}`);
    }
  }

  async function handleScratchpadLoad(runAfterLoad = true) {
    if (!sessionId || !scratchpadInput) return;
    const source = scratchpadInput.value;
    if (!source || !source.trim()) {
      setStatus("Scratchpad is empty.");
      return;
    }
    try {
      await api(`/api/session/${sessionId}/program`, "POST", {
        source,
        filename: "scratchpad.sam",
      });
      clearConsole();
      clearCaptureData("No capture data.");
      setStatus(
        runAfterLoad ? "Scratchpad loaded; running…" : "Scratchpad loaded."
      );
      await refreshState(true);
      if (runAfterLoad) await executeRun(false);
    } catch (err) {
      setStatus(`Scratchpad load failed: ${err.message}`);
      showConsoleMessage(`Scratchpad error: ${err.message}`);
    }
  }

  function clearScratchpad() {
    if (!scratchpadInput) return;
    scratchpadInput.value = "";
    setStatus("Scratchpad cleared.");
  }

  function toggleScratchpad() {
    if (!scratchpadSection || !scratchpadToggleButton) return;
    const isHidden = scratchpadSection.classList.toggle("hidden");
    scratchpadToggleButton.textContent = isHidden
      ? "Show Scratchpad"
      : "Hide Scratchpad";
    if (!isHidden && scratchpadInput) scratchpadInput.focus();
  }

  function updateScratchpadToggleLabel() {
    if (!scratchpadSection || !scratchpadToggleButton) return;
    scratchpadToggleButton.textContent = scratchpadSection.classList.contains(
      "hidden"
    )
      ? "Show Scratchpad"
      : "Hide Scratchpad";
  }

  function showConsoleMessage(message) {
    if (!consoleOutput || !message) return;
    extraConsoleMessages.push(message);
    renderConsole(latestConsoleLines);
  }

  function clearConsole(extraOnly = false) {
    if (!consoleOutput) return;
    if (!extraOnly) latestConsoleLines = [];
    if (extraConsoleMessages.length) extraConsoleMessages.length = 0;
    renderConsole(extraOnly ? latestConsoleLines : []);
  }

  async function handleProgramClick(event) {
    const row = event.target.closest("li");
    if (!row || !sessionId) return;
    const index = parseInt(row.dataset.index, 10);
    if (Number.isNaN(index)) return;
    try {
      await api(`/api/session/${sessionId}/breakpoints`, "POST", {
        toggle: index,
      });
      await refreshState(true);
    } catch (err) {
      setStatus(`Breakpoint update failed: ${err.message}`);
    }
  }

  async function refreshState(force = false) {
    if (!sessionId || refreshing) return;
    refreshing = true;
    try {
      const state = await api(`/api/session/${sessionId}/state`);
      renderState(state, force);
    } catch (err) {
      setStatus(`State refresh failed: ${err.message}`);
    } finally {
      refreshing = false;
    }
  }

  function renderState(state, forceScroll) {
    if (!state) return;

    const running = state.status === "RUNNING" || state.status === "CAPTURING";
    const programLoaded = !!state.programLoaded;
    const stoppedAtBreakpoint =
      !running && state.status === "STOPPED" && state.breakpointActive;

    runButton.disabled = running || !programLoaded;
    captureButton.disabled = running || !programLoaded;
    stepButton.disabled = running || !programLoaded;
    stopButton.disabled = !running;
    resetButton.disabled = running || !programLoaded;
    delayInput.disabled = running;
    if (openButton) openButton.disabled = running;
    if (scratchpadToggleButton) scratchpadToggleButton.disabled = running;
    if (scratchpadRunButton) scratchpadRunButton.disabled = running;
    if (scratchpadClearButton) scratchpadClearButton.disabled = running;

    delayInput.value = state.runDelay;
    const filename = state.filename ? ` · ${state.filename}` : "";
    setStatus(`${state.status}${filename}`);

    const autoScroll = forceScroll || running || stoppedAtBreakpoint;
    renderProgram(state.program, autoScroll);
    renderRegisters(state.registers || []);
    renderStack(state.stack || []);
    renderHeap(state.heap || []);
    renderConsole(state.console || []);
    updateCaptureFromState(state);
  }

  function renderProgram(program, autoScroll) {
    programList.innerHTML = "";
    instructionLookup.clear();
    if (!program || !Array.isArray(program.instructions)) return;
    const frag = document.createDocumentFragment();
    program.instructions.forEach((instr) => {
      instructionLookup.set(instr.index, instr);
      const li = document.createElement("li");
      li.dataset.index = instr.index;
      li.textContent = `${instr.index}: ${instr.text}${
        instr.label ? `  (<= ${instr.label})` : ""
      }`;
      if (instr.breakpoint) li.classList.add("breakpoint");
      if (instr.isLastExecuted) li.classList.add("current");
      else if (instr.isNext) li.classList.add("next");
      frag.appendChild(li);
    });
    programList.appendChild(frag);

    if (autoScroll) {
      requestAnimationFrame(() => {
        const target =
          programList.querySelector("li.next") ||
          programList.querySelector("li.current");
        if (target)
          target.scrollIntoView({ block: "center", behavior: "smooth" });
      });
    }
  }

  function renderRegisters(registers) {
    registerTable.innerHTML = "";
    const frag = document.createDocumentFragment();
    registers.forEach((reg) => {
      const row = document.createElement("tr");
      const nameCell = document.createElement("td");
      nameCell.textContent = reg.name;
      const valueCell = document.createElement("td");
      valueCell.textContent = reg.value;
      row.appendChild(nameCell);
      row.appendChild(valueCell);
      frag.appendChild(row);
    });
    registerTable.appendChild(frag);
  }

  function renderStack(stack) {
    stackTable.innerHTML = "";
    const frag = document.createDocumentFragment();
    for (let i = stack.length - 1; i >= 0; i -= 1) {
      const item = stack[i];
      const row = document.createElement("tr");
      const indexCell = document.createElement("td");
      indexCell.textContent = item.index;
      const valueCell = document.createElement("td");
      valueCell.textContent = `${item.display} (${item.type})`;
      row.appendChild(indexCell);
      row.appendChild(valueCell);
      frag.appendChild(row);
    }
    stackTable.appendChild(frag);
  }

  function renderHeap(allocations) {
    heapContent.innerHTML = "";
    if (!allocations.length) {
      heapContent.textContent = "Heap is empty.";
      return;
    }
    const frag = document.createDocumentFragment();
    allocations.forEach((alloc) => {
      const div = document.createElement("div");
      div.className = "heap-allocation";
      const header = document.createElement("div");
      header.textContent = `@${alloc.address} · size ${alloc.size}`;
      div.appendChild(header);
      if (Array.isArray(alloc.cells) && alloc.cells.length) {
        const list = document.createElement("ul");
        alloc.cells.forEach((cell) => {
          const li = document.createElement("li");
          li.textContent = `+${cell.offset}: ${cell.display} (${cell.type})`;
          list.appendChild(li);
        });
        div.appendChild(list);
      }
      frag.appendChild(div);
    });
    heapContent.appendChild(frag);
  }

  function renderConsole(lines) {
    latestConsoleLines = Array.isArray(lines) ? [...lines] : [];
    const merged = latestConsoleLines.concat(extraConsoleMessages);
    consoleOutput.textContent = merged.join("\n");
  }

  function handleCaptureSelection(event) {
    if (!captureData || !captureData.steps || !captureData.steps.length) return;
    const item = event.target.closest("li");
    if (!item) return;
    const index = parseInt(item.dataset.index, 10);
    if (Number.isNaN(index)) return;
    if (index === captureSelectedIndex) return;
    captureSelectedIndex = index;
    renderCaptureSteps();
  }

  function updateCaptureFromState(state) {
    if (!state) return;
    const isCapturing = state.status === "CAPTURING";

    if (!state.captureAvailable) {
      if (isCapturing) {
        clearCaptureData("Capturing…", { visible: true });
        ensureCaptureDataLoaded(true);
      } else {
        clearCaptureData("No capture data.");
      }
      lastCaptureStatus = state.status;
      return;
    }

    setCapturePanelVisibility(true);

    const statusTransitionedFromCapturing =
      lastCaptureStatus === "CAPTURING" && state.status !== "CAPTURING";

    if (!captureData && !captureLoading) {
      ensureCaptureDataLoaded(false);
    } else if (isCapturing || statusTransitionedFromCapturing) {
      ensureCaptureDataLoaded(true);
    }

    if (captureLoading) {
      if (!captureData || !captureData.steps || !captureData.steps.length)
        renderCaptureLoading();
      lastCaptureStatus = state.status;
      return;
    }

    renderCaptureSteps();
    lastCaptureStatus = state.status;
  }

  async function ensureCaptureDataLoaded(force) {
    if (!sessionId) return;
    if (captureLoading) return;
    if (!force && captureData && captureData.steps && captureData.steps.length)
      return;

    captureLoading = true;
    const hasExistingData =
      captureData &&
      Array.isArray(captureData.steps) &&
      captureData.steps.length;
    if (!hasExistingData) renderCaptureLoading();
    else captureMeta.textContent = "Updating capture…";
    setCapturePanelVisibility(true);
    try {
      const payload = await api(`/api/session/${sessionId}/capture`);
      const steps =
        payload && Array.isArray(payload.steps) ? payload.steps : [];
      captureData = {
        count:
          payload && typeof payload.count === "number"
            ? payload.count
            : steps.length,
        steps,
      };

      if (!captureData.steps.length) {
        clearCaptureData("No capture data.");
        return;
      }

      if (
        captureSelectedIndex < 0 ||
        captureSelectedIndex >= captureData.steps.length
      )
        captureSelectedIndex = 0;

      renderCaptureSteps();
    } catch (err) {
      const message = err && err.message ? err.message : "Capture load failed.";
      showCaptureError(message);
      setStatus(`Capture load failed: ${message}`);
      captureData = null;
    } finally {
      captureLoading = false;
    }
  }

  function renderCaptureLoading() {
    setCapturePanelVisibility(true);
    captureMeta.textContent = "Loading capture…";
    captureSummary.textContent = "Loading capture data…";
    captureList.innerHTML = "";
    captureRegisters.innerHTML = "";
    captureStack.innerHTML = "";
  }

  function renderCaptureSteps() {
    if (!captureData || !captureData.steps || !captureData.steps.length) {
      clearCaptureData("No capture data.");
      return;
    }

    setCapturePanelVisibility(true);
    const count = captureData.steps.length;
    captureMeta.textContent = `${count} step${count === 1 ? "" : "s"} captured`;

    if (captureSelectedIndex < 0 || captureSelectedIndex >= count)
      captureSelectedIndex = 0;

    captureList.innerHTML = "";
    const frag = document.createDocumentFragment();
    captureData.steps.forEach((step, idx) => {
      const li = document.createElement("li");
      li.dataset.index = idx;
      const instruction = describeInstruction(step.lastPc);
      li.textContent = `#${idx + 1} · ${instruction} (PC ${step.lastPc})`;
      if (idx === captureSelectedIndex) li.classList.add("selected");
      frag.appendChild(li);
    });
    captureList.appendChild(frag);

    const currentStep = captureData.steps[captureSelectedIndex];
    const stackSize = currentStep.stack ? currentStep.stack.length : 0;
    captureSummary.textContent = `Step #${
      captureSelectedIndex + 1
    } · After ${describeInstruction(currentStep.lastPc)} (PC ${
      currentStep.lastPc
    }) · Stack size ${stackSize}`;

    renderCaptureRegistersTable(currentStep.registers || []);
    renderCaptureStackTable(currentStep.stack || []);
  }

  function renderCaptureRegistersTable(registers) {
    captureRegisters.innerHTML = "";
    if (!registers.length) {
      const row = document.createElement("tr");
      row.className = "capture-table-empty";
      const cell = document.createElement("td");
      cell.colSpan = 2;
      cell.textContent = "No register data.";
      row.appendChild(cell);
      captureRegisters.appendChild(row);
      return;
    }
    const frag = document.createDocumentFragment();
    registers.forEach((reg) => {
      const row = document.createElement("tr");
      const nameCell = document.createElement("td");
      const valueCell = document.createElement("td");
      const alias = REGISTER_NAMES[reg.index] || `R${reg.index}`;
      nameCell.textContent = alias;
      valueCell.textContent = reg.value;
      row.appendChild(nameCell);
      row.appendChild(valueCell);
      frag.appendChild(row);
    });
    captureRegisters.appendChild(frag);
  }

  function renderCaptureStackTable(stack) {
    captureStack.innerHTML = "";
    if (!stack.length) {
      const row = document.createElement("tr");
      row.className = "capture-table-empty";
      const cell = document.createElement("td");
      cell.colSpan = 2;
      cell.textContent = "No stack data.";
      row.appendChild(cell);
      captureStack.appendChild(row);
      return;
    }
    const frag = document.createDocumentFragment();
    for (let i = stack.length - 1; i >= 0; i -= 1) {
      const cell = stack[i];
      const row = document.createElement("tr");
      const indexCell = document.createElement("td");
      const valueCell = document.createElement("td");
      indexCell.textContent = cell.index;
      valueCell.textContent = `${cell.display} (${cell.type})`;
      row.appendChild(indexCell);
      row.appendChild(valueCell);
      frag.appendChild(row);
    }
    captureStack.appendChild(frag);
  }

  function describeInstruction(pc) {
    if (!Number.isInteger(pc)) return `PC ${pc}`;
    const entry = instructionLookup.get(pc);
    if (!entry) return `PC ${pc}`;
    const suffix = entry.label ? `  (<= ${entry.label})` : "";
    return `${entry.text}${suffix}`;
  }

  function clearCaptureData(
    message = "Run a capture to populate this view.",
    options = {}
  ) {
    const { visible = false } = options;
    captureData = null;
    captureSelectedIndex = -1;
    captureLoading = false;
    captureMeta.textContent = message;
    captureSummary.textContent = message;
    captureList.innerHTML = "";
    captureRegisters.innerHTML = "";
    captureStack.innerHTML = "";
    setCapturePanelVisibility(visible);
  }

  function showCaptureError(message) {
    setCapturePanelVisibility(true);
    captureMeta.textContent = `Capture error: ${message}`;
    captureSummary.textContent = `Capture error: ${message}`;
    captureRegisters.innerHTML = "";
    captureStack.innerHTML = "";
    captureList.innerHTML = "";
  }

  function setCapturePanelVisibility(visible) {
    if (!capturePanel) return;
    if (!visible) {
      cancelCaptureDrag();
      capturePanel.classList.add("hidden");
      return;
    }

    if (!capturePanelDragged) resetCapturePanelAnchors();
    const wasHidden = capturePanel.classList.contains("hidden");
    capturePanel.classList.remove("hidden");
    if (wasHidden) setCapturePanelCollapsed(captureCollapsePreference, false);
    clampCapturePanelToViewport();
  }

  function setCapturePanelCollapsed(collapsed, savePreference = true) {
    if (!capturePanel) return;
    const targetCollapsed = !!collapsed;
    if (targetCollapsed && !capturePanelDragged) anchorCapturePanelPosition();
    capturePanelCollapsed = targetCollapsed;
    if (savePreference) captureCollapsePreference = capturePanelCollapsed;
    capturePanel.classList.toggle("capture-collapsed", capturePanelCollapsed);
    if (captureCollapseButton)
      captureCollapseButton.disabled = capturePanelCollapsed;
    if (captureExpandButton)
      captureExpandButton.disabled = !capturePanelCollapsed;
    if (!capturePanelCollapsed && !capturePanel.classList.contains("hidden"))
      clampCapturePanelToViewport();
  }

  function anchorCapturePanelPosition() {
    if (!capturePanel) return;
    const rect = capturePanel.getBoundingClientRect();
    capturePanel.style.left = `${rect.left}px`;
    capturePanel.style.top = `${rect.top}px`;
    capturePanel.style.right = "auto";
    capturePanel.style.bottom = "auto";
    capturePanelDragged = true;
  }

  function startCaptureDrag(e) {
    if (!capturePanel || capturePanel.classList.contains("hidden")) return;
    if (typeof e.button === "number" && e.button !== 0) return;
    if (typeof e.preventDefault === "function") e.preventDefault();
    captureDragPointerId = e.pointerId;
    const rect = capturePanel.getBoundingClientRect();
    captureDragOffsetX = e.clientX - rect.left;
    captureDragOffsetY = e.clientY - rect.top;
    capturePanel.classList.add("capture-dragging");
    capturePanel.style.right = "auto";
    capturePanel.style.bottom = "auto";
    if (captureDragHandle && captureDragHandle.setPointerCapture)
      captureDragHandle.setPointerCapture(e.pointerId);
    window.addEventListener("pointermove", handleCaptureDragMove);
    window.addEventListener("pointerup", endCaptureDrag);
  }

  function handleCaptureDragMove(e) {
    if (captureDragPointerId !== e.pointerId || !capturePanel) return;
    updateCapturePanelPosition(e.clientX, e.clientY);
  }

  function updateCapturePanelPosition(clientX, clientY) {
    if (!capturePanel) return;
    const width = capturePanel.offsetWidth;
    const height = capturePanel.offsetHeight;
    const minX = 16;
    const minY = 16;
    const maxX = window.innerWidth - width - minX;
    const maxY = window.innerHeight - height - minY;
    const left = Math.min(maxX, Math.max(minX, clientX - captureDragOffsetX));
    const top = Math.min(maxY, Math.max(minY, clientY - captureDragOffsetY));
    capturePanel.style.left = `${left}px`;
    capturePanel.style.top = `${top}px`;
    capturePanelDragged = true;
  }

  function endCaptureDrag(e) {
    if (captureDragPointerId !== e.pointerId) return;
    if (captureDragHandle && captureDragHandle.releasePointerCapture)
      captureDragHandle.releasePointerCapture(e.pointerId);
    window.removeEventListener("pointermove", handleCaptureDragMove);
    window.removeEventListener("pointerup", endCaptureDrag);
    captureDragPointerId = null;
    if (capturePanel) capturePanel.classList.remove("capture-dragging");
    clampCapturePanelToViewport();
  }

  function cancelCaptureDrag() {
    if (
      captureDragPointerId !== null &&
      captureDragHandle &&
      captureDragHandle.releasePointerCapture
    ) {
      try {
        captureDragHandle.releasePointerCapture(captureDragPointerId);
      } catch (_) {
        /* ignore */
      }
    }
    window.removeEventListener("pointermove", handleCaptureDragMove);
    window.removeEventListener("pointerup", endCaptureDrag);
    captureDragPointerId = null;
    if (capturePanel) capturePanel.classList.remove("capture-dragging");
    clampCapturePanelToViewport();
  }

  function clampCapturePanelToViewport() {
    if (!capturePanel || capturePanel.classList.contains("hidden")) return;
    const rect = capturePanel.getBoundingClientRect();
    const width = rect.width;
    const height = rect.height;
    const minX = 16;
    const minY = 16;
    const maxX = window.innerWidth - width - minX;
    const maxY = window.innerHeight - height - minY;
    let left = rect.left;
    let top = rect.top;
    let adjusted = false;

    if (left < minX) {
      left = minX;
      adjusted = true;
    }
    if (top < minY) {
      top = minY;
      adjusted = true;
    }
    if (left > maxX) {
      left = maxX;
      adjusted = true;
    }
    if (top > maxY) {
      top = maxY;
      adjusted = true;
    }

    if (adjusted) {
      capturePanel.style.left = `${left}px`;
      capturePanel.style.top = `${top}px`;
      capturePanel.style.right = "auto";
      capturePanel.style.bottom = "auto";
      capturePanelDragged = true;
    }
  }

  function resetCapturePanelAnchors() {
    if (!capturePanel) return;
    capturePanel.style.left = "";
    capturePanel.style.top = "";
    capturePanel.style.right = "";
    capturePanel.style.bottom = "";
    capturePanelDragged = false;
  }

  async function api(path, method = "GET", body) {
    const options = { method };
    if (body !== undefined) {
      options.headers = { "Content-Type": "application/json" };
      options.body = JSON.stringify(body);
    }
    let requestUrl;
    if (/^https?:/i.test(path)) requestUrl = path;
    else {
      const normalized = path.replace(/^\/+/, "");
      requestUrl = new URL(normalized, window.location.href).toString();
    }
    const response = await fetch(requestUrl, options);
    const text = await response.text();
    if (!response.ok) {
      let message = response.statusText || "Request failed";
      try {
        if (text) {
          const payload = JSON.parse(text);
          if (payload && payload.error) message = payload.error;
        }
      } catch (_) {
        /* ignore JSON parse errors */
      }
      throw new Error(message);
    }
    if (!text) return {};
    try {
      return JSON.parse(text);
    } catch (_) {
      return {};
    }
  }

  function setStatus(message) {
    statusEl.textContent = message;
  }

  init();
})();
