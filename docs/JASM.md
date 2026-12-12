# Jasm — class-file browsing, disassembly and method editing

Read-only view for JVM `.class` files, javap-style bytecode listing, and a
restricted method-body editor. The viewer opens from the file lists and from
entries inside an archive; disassembly and method editing are one toolbar
action away.

## What it shows

Tapping a `.class` file (or a `.class` entry inside a jar/zip/archive) opens
the class viewer with a javap-style summary:

- class name, source file, class-file version with the Java release it maps to
- access flags (public / abstract / final / interface / enum / module ...)
- superclass and implemented interfaces
- constant-pool entry count
- fields with type, name, access flags and attribute names
- methods with rendered parameter and return types, access flags and
  attribute names
- class-level attribute names

The whole text is selectable and can be copied or shared from the toolbar.

## Parser

`feature/jasm/ClassFileParser` reads the JVMS chapter-4 structure in one
pass: magic, version, constant pool (all 17 tags, long/double take two
slots), class header, field table, method table and class attributes.

- Only `Utf8` and `Class` constants are retained; numeric and reference
  entries are skipped. Attribute payloads are skipped too, except
  `SourceFile`, whose value is shown.
- Parsing is strict: a wrong magic, an unknown constant-pool tag, a truncated
  file or an out-of-range index raises `IOException`; the viewer shows the
  message instead of partial output.
- Files larger than 64 MB are rejected before reading.
- No third-party libraries. Offsets and sizes are read as unsigned values
  where the format requires it.

## Bytecode listing (part 2)

The class viewer's toolbar gains a **Bytecode** action. It opens
`BytecodeViewerActivity`, which reads the same file with ASM and prints:

- class version, access flags, name, superclass and interfaces;
- field declarations with descriptors;
- every method with its signature, `MAXSTACK`/`MAXLOCALS`, labels, line-number
  directives and full instruction mnemonics (`ALOAD`, `INVOKEVIRTUAL`,
  `TABLESWITCH`, ...);
- try/catch ranges and their handler labels.

Stack-map frames are skipped (`ClassReader.SKIP_FRAMES`) so the listing stays
close to `javap -c`. The text is selectable and can be copied or shared from
the toolbar.

### Engine

`feature/jasm/BytecodeDisassembler`:

- Accepts a `File` or a `byte[]`; files over 64 MB are rejected up front.
- Reuses ASM `Textifier` through a capped `StringWriter`, so memory stays
  bounded by the 2 MiB character cap even when a class expands enormously.
  Truncated listings carry a marker naming the cap and the real length.
- ASM reports malformed input as unchecked exceptions; the engine converts
  them to `IOException` with a `Cannot read class file:` prefix, matching the
  parser's strictness.

Dependency: `org.ow2.asm:asm`, `asm-tree`, `asm-util` **9.8**, BSD-3-Clause,
pinned in `app/build.gradle`. The dex2jar dependency already pulls
`asm-util` 9.8 transitively (`d2j-jasmin`), so the explicit pins keep the
whole graph on one line instead of mixing versions. The earlier top-level
exclusions only dropped `asm`, `asm-tree` and `asm-commons`, which is why
`asm-util` was already present.

## Entry points

| Source | Path |
| --- | --- |
| File list tap | `.class` files open the viewer directly (same pattern as ELF files) |
| Archive entry tap | `.class` entries inside a browsable archive are staged and opened the same way |
| Open with | "Class viewer" option in the open-with grid routes any file here; non-class bytes show the magic error |
| Bytecode | Toolbar action in the class viewer opens the ASM listing for the same file |

## Limits and next steps

- Modules (`module-info.class`) parse but their `Module` attribute payload is
  not decoded; only the attribute name is listed.
- The listing cap is a fixed 2 MiB per view; larger classes show the first
  part and the truncation marker.
- The viewer and bytecode listing are read-only and do not write back to
  archives. Method edits save to the file on disk.

# Jasm — method editing (part 2)

`Edit method body` in the class-viewer toolbar opens the method editor:
spinner of methods, a monospace body editor, and a save action.

## Format

The body is one instruction per line, javap-shaped operands:

```text
.method run ()V
    .locals 2
    .stack 3
L0:
    new java/util/ArrayList
    dup
    invokespecial java/util/ArrayList.<init>()V
    astore 1
L1:
    aload 1
    aload 0
    getfield BenchDemo.name:Ljava/lang/String;
    invokeinterface java/util/List.add(Ljava/lang/Object;)Z
    return
.end method
```

- `.method <name> <descriptor>` must keep the original name and descriptor;
  renaming or changing arity is rejected.
- `.locals N` is required, `.stack N` is advisory (recomputed on save).
- `.catch <type|all> from <label> to <label> using <label>` defines handlers.
- Labels are `NAME:` lines; jumps take a label: `goto L0`, `ifle L1`.
- Method and field references are `owner.name(descriptor)` and
  `owner.name:type`.
- `ldc` accepts quoted strings, integers, `12.5f`, `12L`, `12.5d`, and class
  literals as `type(descriptor)`.
- Switches use one line each (`tableswitch <default> <low> <high> <label>...`
  and `lookupswitch <default> <key>:<label>...`) bounded to 4,096 cases; their
  cases may not be added, removed, reordered or retargeted.
- `invokedynamic` renders as one line carrying call-site name, descriptor,
  bootstrap handle (`handle(kind,owner.name desc)`) and up to 64 bootstrap
  arguments (`type(desc)` for method/class types, `handle(...)`, or scalar
  constants). Only constant content may change.

Methods containing `ConstantDynamic`, abstract or native methods, and switches
above 4,096 cases stay listed with a reason and remain read-only.

## Assembly

`feature/jasm/ClassAssembler` reads the class with ASM 9.8 (`asm`,
`asm-tree`, `asm-util`, BSD-3-Clause), swaps the one `MethodNode` instruction
list and try/catch list, then re-emits with `COMPUTE_FRAMES | COMPUTE_MAXS`.
Frames must be recomputed because offsets move; common superclasses resolve
reflectively and fall back to `java/lang/Object` when a target class is not
on this process's classpath.

- Interface call flags (`itf`) are carried over from the original body, since
  the text form does not encode them.
- The edited method's debug line table and local-variable table are dropped:
  they describe offsets that no longer exist. Other methods keep theirs.
- The result is re-read before writing; if any instruction is missing the
  save is refused and the file is untouched.
- First save copies the original to `name.class.bak`. The new bytes go to a
  sibling temp file and are moved onto the original (atomic where the
  filesystem supports it).

## Verification

`ClassAssemblerTest` and `ClassAccessEditorTest` build classes with ASM, edit
bodies and access flags, save, and load the results in throwaway class loaders:

- **Edit access flags** lists the class header, fields, and methods in
  declaration order and lets editable visibility/modifier flags be toggled
  (abstract/native methods stay read-only, conflicting visibility flags are
  rejected, and `static`/code-semantic bits stay untouched).
- **Edit annotations** (`ClassAnnotationEditorTest`) lists class, field, and
  method annotations and lets scalar element values (`String`, numbers, `boolean`,
  `char`, `type(...)`) be edited safely while leaving arrays, enums, nested
  annotations, and duplicate descriptors read-only.
- straight-line body edit returns the new constant;
- branch fixture keeps labels and returns both paths;
- constructor round-trip produces an instance;
- try/catch method preserves its `.catch` range and returns;
- `invokeinterface` call still dispatches after assembly;
- bad mnemonic and unknown label are rejected with line numbers, file bytes
  unchanged;
- `invokedynamic` method is reported read-only;
- header rename through body text is rejected.

Emulator smoke: open `BenchDemo.class`, edit `run()`, save (backup created),
pull the rewritten file and run it on a desktop JVM — output and
`invokeinterface` dispatch unchanged.
