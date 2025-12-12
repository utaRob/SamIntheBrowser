## 🌟 Highlights

This software creates a browser interface for SAM assembly code.

- Recreates the SAM Java GUI but in a browser.
- Allows you to set breakpoints in the assembly code. Highlight a row in the program instruction list to create the breakpoint.
- Provides a scratchpad allowing you to execute SAM assembly code.
- The capture functionality allows one to see the stack frame and registers as each instruction is executed.

## ℹ️ Overview

SAM is a Java based emulator utilized to teach compiler design.

See the following link for more details - https://www.cs.cornell.edu/courses/cs212/2008sp/Compiler/SaM/doc/SaMDesign-2.6.2/node3.html

SAM comes with a Java interface, but I thought it would be fun to create a Web interface.

Feel free to do use the code for any purpose.

Much of the web ui code was generated with the use of AI.

Some files of interest in the solution

- build-war.ps1 : Builds the code
- run-local.ps1 : Calls build-war.ps1 to build the code and kicks off the web app locally.
