#   make                  ./dgpuj, or ./dgpuj.exe, for this machine
#   make TARGET=<triple>  for another, e.g. x86_64-pc-windows-msvc
#   make test             test against $JAVA_HOME, a JDK; $OTHER_JAVA_HOME is
#                         a second JDK, which the tests put on PATH
#   make clean
#
# Windows targets build anywhere with clang, lld-link and llvm-dlltool. The
# others build only where they run.

ARCH := $(patsubst arm64,aarch64,$(patsubst amd64,x86_64,$(shell uname -m)))
OS := $(shell uname -s)
ifeq ($(OS),Linux)
HOST := $(ARCH)-unknown-linux-gnu
else ifeq ($(OS),Darwin)
HOST := $(ARCH)-apple-darwin
else
HOST := $(ARCH)-pc-windows-msvc
endif
TARGET ?= $(HOST)

WARNINGS := -Wall -Wextra -Werror

# The last target built, so that switching between targets with the same
# file name rebuilds.
.target: FORCE
	@echo '$(TARGET) $(CC)' | cmp -s - $@ || echo '$(TARGET) $(CC)' > $@
FORCE:

ifneq (,$(findstring -windows-,$(TARGET)))

BIN := dgpuj.exe

ifeq ($(TARGET),x86_64-pc-windows-msvc)
MACHINE := i386:x86-64
else
MACHINE := arm64
endif

# kernel32.lib comes from the IMPORT lines of dgpuj.c. Options start with `-`:
# a Windows shell rewrites `/` as a path.
# The windows subsystem, as javaw.exe: a console program gets a console window.
# The layout is the linker's own: packed smaller, into a single writable and
# executable section, the exe looks like malware to an antivirus.
$(BIN): dgpuj.c Makefile .target
	{ echo "LIBRARY KERNEL32.dll"; echo "EXPORTS"; \
	  sed -n 's/^IMPORT .*[ *]\([A-Za-z]*\)(.*/\1/p' dgpuj.c; } > kernel32.def
	llvm-dlltool -m $(MACHINE) -d kernel32.def -l kernel32.lib
	clang --target=$(TARGET) -Oz -ffreestanding -fno-stack-protector \
		-mno-stack-arg-probe $(WARNINGS) -c dgpuj.c -o dgpuj.obj
	lld-link -nologo -out:$@ -entry:entry -subsystem:windows -nodefaultlib \
		-noimplib dgpuj.obj kernel32.lib
	rm -f kernel32.def kernel32.lib dgpuj.obj
	@echo "$@: $$(wc -c < $@ | tr -d ' ') bytes"

else

BIN := dgpuj

ifneq (,$(findstring -apple-,$(TARGET)))
FLAGS := -arch $(patsubst aarch64,arm64,$(firstword $(subst -, ,$(TARGET))))
else
# Static, so that it needs nothing of the host's libc. Releases use
# CC=musl-gcc, which makes it a few kilobytes.
FLAGS := -static
endif

$(BIN): dgpuj.c Makefile .target
	$(CC) $(FLAGS) -Os $(WARNINGS) -o $@ dgpuj.c

endif

.PHONY: all test clean FORCE
.DEFAULT_GOAL := all
all: $(BIN)

test: $(BIN)
	rm -rf test/out
	mkdir -p test/out
	"$(JAVA_HOME)/bin/javac" -nowarn -d test/out test/*.java
	"$(JAVA_HOME)/bin/java" -cp test/out Tests ./$(BIN) test/out

clean:
	rm -rf dgpuj dgpuj.exe .target test/out kernel32.def kernel32.lib dgpuj.obj
