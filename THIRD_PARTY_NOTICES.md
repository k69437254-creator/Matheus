# Third-party notices

## Google smali / baksmali

Matheus uses `com.android.tools.smali:smali-baksmali:3.0.10` for genuine Dalvik DEX parsing and Smali disassembly. The project source describes smali/baksmali as a full DEX assembler/disassembler and lists the Google Maven artifacts: https://github.com/google/smali .

The Maven POM for the exact artifacts identifies the **BSD 3-Clause License** and the runtime dependency set:

- `smali-baksmali:3.0.10`: `smali-dexlib2:3.0.10`, `smali-util:3.0.10`, Guava `31.1-android`, and JCommander `1.64`.
- `smali-dexlib2:3.0.10`: JSR-305 `3.0.2` and Guava `31.1-android`.

Sources:

- Official project README and artifact coordinates: https://github.com/google/smali
- Exact dexlib2 POM (license and dependencies): https://maven.google.com/com/android/tools/smali/smali-dexlib2/3.0.10/smali-dexlib2-3.0.10.pom
- Exact baksmali POM (license and dependencies): https://maven.google.com/com/android/tools/smali/smali-baksmali/3.0.10/smali-baksmali-3.0.10.pom
- Public API source for DexBackedDexFile and its bounded DEX header validation/string sections: https://raw.githubusercontent.com/google/smali/main/dexlib2/src/main/java/com/android/tools/smali/dexlib2/dexbacked/DexBackedDexFile.java
- Public API source showing `Baksmali.disassembleDexFile(DexFile, File, int, BaksmaliOptions)`: https://raw.githubusercontent.com/google/smali/main/third_party/baksmali/src/main/java/com/android/tools/smali/baksmali/Baksmali.java
- Official `Instruction` API documents code-unit sizing for instruction offsets: https://raw.githubusercontent.com/google/smali/main/dexlib2/src/main/java/com/android/tools/smali/dexlib2/iface/instruction/Instruction.java

The transitive dependencies are declared by the upstream artifacts. They are not repackaged manually by this repository.
