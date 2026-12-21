# dgpuj

Runs `java` on the **discrete GPU**.

```
dgpuj <java> <whatever java takes>
```

`<java>` is a path to a `java`, or `java` for the one on `PATH`:

```
dgpuj C:\jdk-17\bin\java.exe -Xmx4G -cp client.jar;lib\* net.minecraft.client.main.Main
dgpuj java -jar game.jar
```

The rest of the line goes to the JDK's own launcher, as with `java`.

## How

| OS          | What dgpuj does                                                                                                                                       |
| ----------- | ----------------------------------------------------------------------------------------------------------------------------------------------------- |
| **Windows** | Exports `NvOptimusEnablement` and `AmdPowerXpressRequestHighPerformance`, then launches the JVM through the JDK's `jli.dll`, as `javaw.exe` does. |
| **Linux**   | Sets the NVIDIA PRIME render-offload variables, if that driver is loaded and they are not set, then runs `java`.                                     |
| **macOS**   | Runs `java`.                                                                                                                                          |

Windows picks the GPU by the executable of the process that draws, so dgpuj
has to be that process rather than start `java.exe`.

As `javaw`, it opens no console window: output goes only where the parent
sends it, and launch errors appear in a message box.

## Which Java

Java 8 or later, JDK or JRE. On Windows:

- `java` on `PATH` has to be a real Java `bin`, not an installer's shim.
- Java 8 needs `dgpuj.exe` in its `bin`, given the bare word `java`.
- A `<java>` that is not there exits with 1 and no message.

## Build

```
make                    # for this machine
make TARGET=<triple>    # for another, e.g. x86_64-pc-windows-msvc
make test               # tests against $JAVA_HOME, a JDK
```

Windows targets build anywhere with clang, lld-link and llvm-dlltool. The x64
exe is 1,392 bytes, which fits in one TCP packet; CI keeps it that way.

[Releases](https://github.com/harmoniya-net/dgpuj/releases) have one archive
per target, with the binary at its root.

## License

MIT
