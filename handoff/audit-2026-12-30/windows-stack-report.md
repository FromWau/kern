# Windows ends a JVM with 0xC00000FD on a full stack

## Proved by others or by kern's own logs (not run here, needs Windows)
1. Windows with Intel AMX enabled saves about 8 KB more registers on the thread's own stack at each exception.
   OpenJ9 #23244: XSAVE area 11,008 bytes, 8,192 of them AMX TILEDATA. OpenPojo PR #375: context 11,567 bytes on the
   machines that died, 1,663 to 3,263 elsewhere. Two independent measurements. This is the Intel/AMD difference:
   AVX-512 alone does not explain it, AMX does.
2. OpenPojo #375, plain Java on GitHub's Windows runners: 72 of 72 died on large-context machines, none on a small one.
   With -XX:StackShadowPages=20, 0 of 150 died.
3. HotSpot source: shadow zone on Windows x64 is 7 pages (JDK 17) or 8 (21, 25, 27, 28+26), 20 on other x86-64.
   Yellow 3, red 1, reserved 0. All use PAGE_GUARD, which Windows handles itself. HotSpot never calls _resetstkoflw.
4. kern's second probe (run 51596614133): deaths only with work "load", 600000 bytes, five threads one after another;
   7 of 8 Intel machines, both 8573C and 6973P-C. JDK 17 65 of 160, JDK 21 58 of 160, JDK 25 0 of 160.
5. That probe says nothing about flags: they ran only with one thread, where the plain run did not die either. By the
   range in globals.hpp, StackShadowPages=40 (limit 37 on 17, 38 later) and StackRedPages=5 (limit 3) are refused, and
   the probe counted only 0xC00000FD, so a refused start read as "died 0". Work "write" ended with 1 on all machines,
   AMD too: a fault of the probe, not looked into.

## Likely, by reading
- Once native or VM code reaches the yellow zone, 12 KB are left. An 11.5 KB context plus the dispatcher's and
  HotSpot's handler frames do not fit, a 3 KB one does. If the kernel cannot write the context, no handler runs and the
  process ends with the exception's code. ReactOS' KiDispatchException does exactly that; Windows' source was not seen.
- A second defect may add to it: JDK-8394484 (C2's far stack bang commits pages without lowering the TEB's StackLimit).
  Fixed in JDK 28 (eb4e83bddc6, 2026-11-10); backport to 27 open (jdk27u PR 206); none found for 17, 21, 25.
  Its reported crashes were 0xC0000005, not 0xC00000FD.
- JDK-8339569 (PAGE_NOACCESS for the guard zone) is open as PR 34043. PR 32365, which also raised the shadow zone to
  20, was closed on 2026-11-21 to be split up. So no JDK is known to fix 0xC00000FD.
The bug tracker answered 403: bug ids come from the pull requests and commits, which were read.

## What kern should do
- Library: nothing. No code of kern's can catch this; the logger's rule (drop, count, report, go on) stays.
- App: -XX:StackShadowPages=20. It throws StackOverflowError about 48 KB earlier. A larger -Xss only delays the end.
- Tests: do not skip, retry or accept the exit code. Option A (pick): pass -XX:StackShadowPages=20 to the child
  programs that fill their stack. It is the default elsewhere on x86-64, so nothing changes on Linux, and every
  assertion stays. Cost: OpenPojo rejected it because it hid a real bug of theirs (work in a catch on a full stack).
  Option B: leave them red on AMX runners, as now.
  Tests that fill the stack inside the test JVM itself would need it on the test task.

## Open
- Why JDK 25 survives plain Java but not the logger's test.
- Whether 20 pages are enough for kern's programs.
- The failing runner's processor: run 52549639069 attempt 1 did not print it.
- probe/ settles AMX against deaths, and the flag: every AMX machine should die without it and none with it. Never run
  or compiled. "-XX:+UseSerialGC" stands for "no flag"; compare it with the old rates.

## Sources
github.com/eclipse-openj9/openj9/issues/23244, github.com/OpenPojo/openpojo/pull/375 and issues/374,
github.com/brantunger/unruly-engine/issues/1085 and 858, github.com/openjdk/jdk/pull/33729, /32365, /34043,
github.com/openjdk/jdk27u/pull/206, cr.openjdk.org/~arane/windows-stack, reactos ntoskrnl/ke/amd64/except.c
