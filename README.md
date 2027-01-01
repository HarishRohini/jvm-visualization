# jvm-visualization

Interactive pages that show what the JVM does with a small Java program. They are for developers who know Java but not the JVM.

| Chapter | Status |
|---|---|
| 1. [Bytecode](site/01-bytecode/index.html) | Built |
| 2. Class loading | Planned |
| 3. [Memory layout](site/03-memory-layout/index.html) | Built |
| 4. [Allocation and garbage collection](site/04-garbage-collection/index.html) | Built |
| 5. Threads and locks | Planned |
| 6. Interpreter to JIT | Next |
| 7. JIT optimizations | Built separately, not in this repository yet |
| 8. Modern JVM | Planned |

## View

Open any chapter above in a browser, such as `site/01-bytecode/index.html`. There is no build step or server.

## Recapture

With JDK 25, from the repository root:

```bash
java capture/Capture.java
```

```bash
java capture/CaptureLayout.java
```

```bash
java capture/CaptureGc.java
```

The first, for chapter 1, compiles `sample/`, replays each example and rewrites the data the page reads. It fails if the replay differs from `javap`, or from the same calls stepped through in a real JVM. Instructions, int variables and int results are compared; the operand stack can't be, because a debugger can't read it.

The second, for chapter 3, measures every class with up to six fields of five types in four JVM setups. It fails if fields overlap or are misaligned, if declaration order changes a layout, or if an object header doesn't decode to its real age, hash code and lock state.

The third, for chapter 4, takes about a minute. It runs `sample/Orders.java` with G1's region log on, then measures pauses. Its numbers change a little on every run, because they are timings. It fails if the regions don't add up to the sizes in the log, or if a run doesn't show what the page describes.

## Layout

- `sample/`: the pricing program every chapter follows
- `capture/`: the tool that runs the JDK and records what it does
- `data/`: captured output as JSON
- `site/shared/`: styles and the step-through, used by every chapter
- `site/01-bytecode/`: the page, its explanations (`notes.js`) and its data (`capture.js`, generated)
- `site/03-memory-layout/`, `site/04-garbage-collection/`: each page and its data (`capture.js`, generated)
