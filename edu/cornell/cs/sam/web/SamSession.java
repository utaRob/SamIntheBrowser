package edu.cornell.cs.sam.web;

import edu.cornell.cs.sam.core.AssemblerException;
import edu.cornell.cs.sam.core.HeapAllocator;
import edu.cornell.cs.sam.core.Memory;
import edu.cornell.cs.sam.core.Processor;
import edu.cornell.cs.sam.core.Program;
import edu.cornell.cs.sam.core.SamAssembler;
import edu.cornell.cs.sam.core.SymbolTable;
import edu.cornell.cs.sam.core.Sys;
import edu.cornell.cs.sam.core.SystemException;
import edu.cornell.cs.sam.ui.SamGUI;
import edu.cornell.cs.sam.utils.ProgramState;
import edu.cornell.cs.sam.utils.SamThread;

import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Maintains SaM execution state for a single web client session.
 */
public final class SamSession implements edu.cornell.cs.sam.core.Video, SamThread.ThreadParent {
	private static final String[] REGISTER_NAMES = {"PC", "SP", "FBR", "HALT"};
	private static final int MAX_CONSOLE_LINES = 500;

	private final String sessionId;
	private final Sys sys;
	private final Processor proc;
	private final Memory mem;
	private final SamGUI.BreakpointList breakpoints = new SamGUI.BreakpointList();

	private final Object sessionLock = new Object();
	private final List<String> consoleLines = new ArrayList<String>();
	private final List<ProgramState> captureSteps = new ArrayList<ProgramState>();
	private List<ProgramLine> programLines = new ArrayList<ProgramLine>();

	private Program program;
	private String filename;
	private SamExecutionRunner runner;
	private SessionStatus status = SessionStatus.DEFAULT;
	private int runDelay = 64;
	private int lastExecuted = -1;
	private boolean captureMode = false;
	private boolean breakpointStop = false;

	private enum SessionStatus { DEFAULT, READY, RUNNING, CAPTURING, STOPPED, COMPLETED }

	private static final class ProgramLine {
		final int index;
		final String text;
		final String label;

		ProgramLine(int index, String text, String label) {
			this.index = index;
			this.text = text;
			this.label = label;
		}
	}

	public SamSession(String sessionId) {
		this.sessionId = sessionId;
		sys = new Sys();
		proc = sys.cpu();
		mem = sys.mem();
		sys.setVideo(this);
		proc.init();
		mem.init();
	}

	public String getSessionId() {
		return sessionId;
	}

	public String getStatusText() {
		synchronized (sessionLock) {
			return status.name();
		}
	}

	public int getRunDelay() {
		synchronized (sessionLock) {
			return runDelay;
		}
	}

	public void setRunDelay(int delay) {
		synchronized (sessionLock) {
			runDelay = Math.max(delay, 0);
		}
	}

	public void loadProgramFromFile(File file) throws SamSessionException {
		if (file == null) throw new SamSessionException("File reference is null.");
		try (Reader reader = new FileReader(file)) {
			Program prog = SamAssembler.assemble(reader);
			installProgram(prog, file.getName());
		}
		catch (AssemblerException e) {
			throw new SamSessionException("Assembler error: " + e.getMessage(), e);
		}
		catch (IOException e) {
			throw new SamSessionException("I/O error while reading file.", e);
		}
	}

	public void loadProgramFromSource(String source, String suggestedName) throws SamSessionException {
		if (source == null) throw new SamSessionException("Program source is null.");
		try (Reader reader = new StringReader(source)) {
			Program prog = SamAssembler.assemble(reader);
			installProgram(prog, (suggestedName == null || suggestedName.isEmpty()) ? "inline.sam" : suggestedName);
		}
		catch (AssemblerException e) {
			throw new SamSessionException("Assembler error: " + e.getMessage(), e);
		}
		catch (IOException e) {
			throw new SamSessionException("I/O error while reading source.", e);
		}
	}

	private void installProgram(Program prog, String name) throws SamSessionException {
		synchronized (sessionLock) {
			ensureNotRunning();
			proc.init();
			mem.init();
			consoleLines.clear();
			captureSteps.clear();
			breakpoints.deleteAll();
			lastExecuted = -1;
			try {
				proc.load(prog);
			}
			catch (SystemException e) {
				throw new SamSessionException("Could not load program: " + e.getMessage(), e);
			}
			program = prog;
			filename = name;
			rebuildProgramCache();
			status = SessionStatus.READY;
		}
	}

	public void reset() throws SamSessionException {
		synchronized (sessionLock) {
			ensureNotRunning();
			proc.init();
			mem.init();
			consoleLines.clear();
			captureSteps.clear();
			lastExecuted = -1;
			if (program != null)
				status = SessionStatus.READY;
			else
				status = SessionStatus.DEFAULT;
		}
	}

	public void runProgram(boolean capture) throws SamSessionException {
		SamExecutionRunner exec;
		synchronized (sessionLock) {
			ensureProgramLoaded();
			ensureNotRunning();
			if (capture)
				captureSteps.clear();
			captureMode = capture;
			if (breakpointStop) {
				boolean continueRun = advancePastBreakpointLocked();
				breakpointStop = false;
				if (!continueRun) {
					captureMode = false;
					return;
				}
			}
			exec = new SamExecutionRunner(this, proc, breakpoints, runDelay);
			runner = exec;
			status = capture ? SessionStatus.CAPTURING : SessionStatus.RUNNING;
		}
		exec.start();
	}

	public void stepOnce() throws SamSessionException {
		int lastpc;
		synchronized (sessionLock) {
			ensureProgramLoaded();
			ensureNotRunning();
			status = SessionStatus.STOPPED;
			lastpc = proc.get(Processor.PC);
		}

		try {
			proc.step();
		}
		catch (SystemException e) {
			synchronized (sessionLock) {
				appendConsoleLocked("Processor Error: " + e.getMessage());
				status = SessionStatus.COMPLETED;
				lastExecuted = -1;
				breakpointStop = false;
			}
			throw new SamSessionException("Processor error during step.", e);
		}

		synchronized (sessionLock) {
			lastExecuted = lastpc;
			if (proc.get(Processor.HALT) != 0) {
				handleProgramExitLocked();
				status = SessionStatus.COMPLETED;
				lastExecuted = -1;
				breakpointStop = false;
			}
		}
	}

	public void stop() {
		SamExecutionRunner current;
		synchronized (sessionLock) {
			current = runner;
		}
		if (current != null)
			current.interrupt();
	}

	private boolean advancePastBreakpointLocked() throws SamSessionException {
		int lastpc = proc.get(Processor.PC);
		try {
			proc.step();
		}
		catch (SystemException e) {
			appendConsoleLocked("Processor Error: " + e.getMessage());
			status = SessionStatus.COMPLETED;
			lastExecuted = -1;
			throw new SamSessionException("Processor error while resuming from breakpoint.", e);
		}
		lastExecuted = lastpc;
		if (captureMode)
			captureSteps.add(new ProgramState(lastExecuted, mem.getStack(), proc.getRegisters()));
		if (proc.get(Processor.HALT) != 0) {
			handleProgramExitLocked();
			status = SessionStatus.COMPLETED;
			lastExecuted = -1;
			return false;
		}
		return true;
	}

	public void toggleBreakpoint(int index) {
		synchronized (sessionLock) {
			if (index < 0) return;
			if (breakpoints.checkBreakpoint(index))
				breakpoints.deleteBreakpoint(index);
			else
				breakpoints.addBreakpoint(index);
		}
	}

	public void replaceBreakpoints(List<Integer> indices) {
		synchronized (sessionLock) {
			breakpoints.deleteAll();
			if (indices == null) return;
			for (Integer idx : indices)
				if (idx != null && idx >= 0)
					breakpoints.addBreakpoint(idx);
		}
	}

	public List<Integer> getBreakpoints() {
		synchronized (sessionLock) {
			return breakpoints.getAll();
		}
	}

	public List<ProgramState> getCaptureStepsSnapshot() {
		synchronized (sessionLock) {
			return new ArrayList<ProgramState>(captureSteps);
		}
	}

	public Map<String, Object> snapshot() {
		synchronized (sessionLock) {
			Map<String, Object> root = new LinkedHashMap<String, Object>();
			root.put("sessionId", sessionId);
			root.put("status", status.name());
			root.put("runDelay", runDelay);
			root.put("programLoaded", Boolean.valueOf(program != null));
			root.put("filename", filename);
			root.put("breakpoints", new ArrayList<Integer>(breakpoints.getAll()));
			root.put("lastExecuted", Integer.valueOf(lastExecuted));
			root.put("pc", Integer.valueOf(program != null ? proc.get(Processor.PC) : -1));
			root.put("halt", Integer.valueOf(program != null ? proc.get(Processor.HALT) : 0));
			root.put("breakpointActive", Boolean.valueOf(breakpointStop));
			root.put("captureAvailable", Boolean.valueOf(!captureSteps.isEmpty()));
			root.put("console", new ArrayList<String>(consoleLines));
			root.put("registers", snapshotRegistersLocked());
			root.put("stack", snapshotStackLocked());
			root.put("heap", snapshotHeapLocked());
			root.put("program", snapshotProgramLocked());
			return root;
		}
	}

	@Override
	public void threadEvent(int code, Object data) {
		synchronized (sessionLock) {
			if (code == SamExecutionRunner.THREAD_STEP) {
				if (data instanceof Integer)
					lastExecuted = ((Integer) data).intValue();
				if (captureMode)
					captureSteps.add(new ProgramState(lastExecuted, mem.getStack(), proc.getRegisters()));
				return;
			}

			runner = null;
			switch (code) {
				case SamExecutionRunner.THREAD_BREAKPOINT:
					status = SessionStatus.STOPPED;
					captureMode = false;
					breakpointStop = true;
					return;

				case SamThread.THREAD_INTERRUPTED:
					status = SessionStatus.STOPPED;
					captureMode = false;
					breakpointStop = false;
					return;

				case SamThread.THREAD_EXCEPTION:
					appendConsoleLocked("Processor Error: " + ((data == null) ? "Unknown" : data.toString()));
					status = SessionStatus.COMPLETED;
					captureMode = false;
					lastExecuted = -1;
					breakpointStop = false;
					return;

				case SamThread.THREAD_EXIT_OK:
					handleProgramExitLocked();
					status = SessionStatus.COMPLETED;
					captureMode = false;
					lastExecuted = -1;
					breakpointStop = false;
					return;

				default:
					status = SessionStatus.COMPLETED;
					captureMode = false;
					lastExecuted = -1;
					breakpointStop = false;
			}
		}
	}

	@Override
	public void writeString(String str) {
		appendConsole("Processor Output: " + str);
	}

	@Override
	public void writeInt(int i) {
		appendConsole("Processor Output: " + i);
	}

	@Override
	public void writeFloat(float f) {
		appendConsole("Processor Output: " + f);
	}

	@Override
	public void writeChar(char c) {
		appendConsole("Processor Output: " + c);
	}

	@Override
	public int readInt() {
		appendConsole("Input request (INT) not supported in web mode; returning 0.");
		return 0;
	}

	@Override
	public float readFloat() {
		appendConsole("Input request (FLOAT) not supported in web mode; returning 0.");
		return 0.0f;
	}

	@Override
	public char readChar() {
		appendConsole("Input request (CHAR) not supported in web mode; returning null character.");
		return (char) 0;
	}

	@Override
	public String readString() {
		appendConsole("Input request (STRING) not supported in web mode; returning empty string.");
		return "";
	}

	private void ensureProgramLoaded() throws SamSessionException {
		if (program == null)
			throw new SamSessionException("No program is currently loaded.");
	}

	private void ensureNotRunning() throws SamSessionException {
		if (runner != null)
			throw new SamSessionException("Program is already running.");
	}

	private void rebuildProgramCache() {
		List<ProgramLine> lines = new ArrayList<ProgramLine>();
		if (program != null) {
			SymbolTable symbols = program.getSymbolTable();
			for (int i = 0; i < program.getLength(); i++) {
				Collection<String> labels = symbols.resolveSymbols(i);
				String label = null;
				if (labels != null && !labels.isEmpty())
					label = java.lang.String.join(", ", labels);
				lines.add(new ProgramLine(i, program.getInst(i).toString(), label));
			}
		}
		programLines = lines;
	}

	private void handleProgramExitLocked() {
		try {
			appendConsoleLocked("Exit Code: " + mem.getMem(0).toString());
		}
		catch (SystemException e) {
			appendConsoleLocked("No exit code provided");
		}

		if (proc.get(Processor.SP) != 1)
			appendConsoleLocked("Warning: You do not have one item remaining on the stack");

		HeapAllocator heap = mem.getHeapAllocator();
		if (heap != null) {
			Iterator<HeapAllocator.Allocation> iter = heap.getAllocations();
			if (iter.hasNext())
				appendConsoleLocked("Warning: Your program leaks memory");
		}
	}

	private void appendConsole(String message) {
		synchronized (sessionLock) {
			appendConsoleLocked(message);
		}
	}

	private void appendConsoleLocked(String message) {
		consoleLines.add(message);
		if (consoleLines.size() > MAX_CONSOLE_LINES)
			consoleLines.remove(0);
	}

	private List<Map<String, Object>> snapshotRegistersLocked() {
		int[] regs = proc.getRegisters();
		List<Map<String, Object>> list = new ArrayList<Map<String, Object>>(regs.length);
		for (int i = 0; i < regs.length; i++) {
			Map<String, Object> entry = new LinkedHashMap<String, Object>();
			String name = (i < REGISTER_NAMES.length) ? REGISTER_NAMES[i] : ("R" + i);
			entry.put("name", name);
			entry.put("value", Integer.valueOf(regs[i]));
			list.add(entry);
		}
		return list;
	}

	private List<Map<String, Object>> snapshotStackLocked() {
		List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
		List<Memory.Data> stack = mem.getStack();
		for (int i = 0; i < stack.size(); i++) {
			Memory.Data data = stack.get(i);
			Map<String, Object> entry = new LinkedHashMap<String, Object>();
			entry.put("index", Integer.valueOf(i));
			entry.put("value", Integer.valueOf(data.getValue()));
			entry.put("type", data.getType().name());
			entry.put("display", data.toString());
			list.add(entry);
		}
		return list;
	}

	private List<Map<String, Object>> snapshotHeapLocked() {
		List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
		HeapAllocator heap = mem.getHeapAllocator();
		if (heap == null) return list;

		Iterator<HeapAllocator.Allocation> iter = heap.getAllocations();
		while (iter.hasNext()) {
			HeapAllocator.Allocation alloc = iter.next();
			Map<String, Object> entry = new LinkedHashMap<String, Object>();
			entry.put("address", Integer.valueOf(alloc.getAddr()));
			entry.put("size", Integer.valueOf(alloc.getSize()));
			entry.put("cells", snapshotAllocationCells(alloc));
			list.add(entry);
		}
		return list;
	}

	private List<Map<String, Object>> snapshotAllocationCells(HeapAllocator.Allocation alloc) {
		List<Map<String, Object>> cells = new ArrayList<Map<String, Object>>();
		List<Memory.Data> dataList;
		try {
			dataList = mem.getAllocation(alloc);
		}
		catch (RuntimeException ex) {
			Map<String, Object> cell = new LinkedHashMap<String, Object>();
			cell.put("offset", Integer.valueOf(-1));
			cell.put("value", Integer.valueOf(0));
			cell.put("type", "ERROR");
			cell.put("display", "Unable to inspect allocation: " + ex.getMessage());
			cells.add(cell);
			return cells;
		}
		for (int i = 0; i < dataList.size(); i++) {
			Memory.Data data = dataList.get(i);
			Map<String, Object> cell = new LinkedHashMap<String, Object>();
			cell.put("offset", Integer.valueOf(i));
			cell.put("value", Integer.valueOf(data.getValue()));
			cell.put("type", data.getType().name());
			cell.put("display", data.toString());
			cells.add(cell);
		}
		return cells;
	}

	private Map<String, Object> snapshotProgramLocked() {
		Map<String, Object> map = new LinkedHashMap<String, Object>();
		map.put("filename", filename);
		map.put("length", Integer.valueOf(programLines.size()));
		int pc = (program != null) ? proc.get(Processor.PC) : -1;
		List<Map<String, Object>> instructions = new ArrayList<Map<String, Object>>(programLines.size());
		for (ProgramLine line : programLines) {
			Map<String, Object> entry = new LinkedHashMap<String, Object>();
			entry.put("index", Integer.valueOf(line.index));
			entry.put("text", line.text);
			entry.put("label", line.label);
			entry.put("breakpoint", Boolean.valueOf(breakpoints.checkBreakpoint(line.index)));
			entry.put("isNext", Boolean.valueOf(line.index == pc));
			entry.put("isLastExecuted", Boolean.valueOf(line.index == lastExecuted));
			instructions.add(entry);
		}
		map.put("instructions", instructions);
		return map;
	}
}
