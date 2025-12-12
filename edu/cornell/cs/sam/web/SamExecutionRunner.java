package edu.cornell.cs.sam.web;

import edu.cornell.cs.sam.core.Processor;
import edu.cornell.cs.sam.ui.SamGUI;
import edu.cornell.cs.sam.utils.SamThread;

/**
 * Background runner that mirrors the legacy Swing RunThread behaviour.
 */
final class SamExecutionRunner extends SamThread {
	static final int THREAD_BREAKPOINT = 3;
	static final int THREAD_STEP = 4;

	private final Processor proc;
	private final SamGUI.BreakpointList breakpoints;
	private final int delay;

	SamExecutionRunner(ThreadParent parent, Processor proc,
			SamGUI.BreakpointList breakpoints, int delay) {
		setParent(parent);
		this.proc = proc;
		this.breakpoints = breakpoints;
		this.delay = Math.max(delay, 0);
	}

	@Override
	public void execute() throws Exception {
		ThreadParent parent = getParent();

		while (proc.get(Processor.HALT) == 0) {
			if (interruptRequested()) {
				parent.threadEvent(THREAD_INTERRUPTED, null);
				return;
			}

			int executing = proc.get(Processor.PC);
			if (breakpoints != null && breakpoints.checkBreakpoint(executing)) {
				parent.threadEvent(THREAD_BREAKPOINT, executing);
				return;
			}

			proc.step();
			parent.threadEvent(THREAD_STEP, executing);

			if (delay > 0) {
				try {
					Thread.sleep(delay);
				}
				catch (InterruptedException e) {
					continue;
				}
			}
		}
		parent.threadEvent(THREAD_EXIT_OK, null);
	}
}
