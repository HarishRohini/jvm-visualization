# jvm-visualization

Interactive pages that show what the JVM does with a small Java program. They are for developers who know Java but not the JVM.

| Chapter | Status |
|---|---|
| 1. [Bytecode](site/01-bytecode/index.html) | Built |
| 2. Class loading | Planned |
| 3. [Memory layout](site/03-memory-layout/index.html) | Built |
| 4. Allocation and garbage collection | Next |
| 5. Threads and locks | Planned |
| 6. Interpreter to JIT | Planned |
| 7. JIT optimizations | Built separately, not in this repository yet |
| 8. Modern JVM | Planned |

## View

Open `site/01-bytecode/index.html` or `site/03-memory-layout/index.html` in a browser. There is no build step or server.

## Recapture

With JDK 25, from the repository root:

```bash
java capture/Capture.java
```

```bash
java capture/CaptureLayout.java
```

The first, for chapter 1, compiles `sample/`, replays each example and rewrites the data the page reads. It fails if the replay differs from `javap`, or from the same calls stepped through in a real JVM. Instructions, int variables and int results are compared; the operand stack can't be, because a debugger can't read it.

The second, for chapter 3, measures every class with up to six fields of five types in four JVM setups. It fails if fields overlap or are misaligned, if declaration order changes a layout, or if an object header doesn't decode to its real age, hash code and lock state.

## Layout

- `sample/`: the pricing program every chapter follows
- `capture/`: the tool that runs the JDK and records what it does
- `data/`: captured output as JSON
- `site/shared/`: styles and the step-through, used by every chapter
- `site/01-bytecode/`: the page, its explanations (`notes.js`) and its data (`capture.js`, generated)
- `site/03-memory-layout/`: the page and its data (`capture.js`, generated)
