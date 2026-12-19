package io.github.kotlinmania.build;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import javax.inject.Inject;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.initialization.IncludedBuild;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Copy;
import org.gradle.api.tasks.Exec;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.Sync;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.testing.AbstractTestTask;
import org.gradle.api.tasks.testing.Test;
import org.gradle.process.ExecOperations;

/**
 * Compiles per-target C static wrappers and JVM/Android JNI shared libraries.
 */
public final class FfiBuildSupport {
    // Kotlin/Native's AndroidLinker uses API 21 for arm64 and x64.
    private static final String KOTLIN_NATIVE_ANDROID_API = "21";

    private FfiBuildSupport() {}

    public abstract static class ExecTask extends DefaultTask {
        @Inject
        public abstract ExecOperations getExecOperations();
    }

    public abstract static class AndroidJniCompileTask extends ExecTask {
        @OutputDirectory
        public abstract DirectoryProperty getNativeDirectory();
    }

    public abstract static class WasmWasiCCompileTask extends ExecTask {
        @OutputDirectory
        public abstract DirectoryProperty getOutputDirectory();
    }

    public abstract static class ExtractHostTestDependencyNativesTask extends DefaultTask {
        @Classpath
        public abstract ConfigurableFileCollection getRuntimeClasspath();

        @Input
        public abstract Property<String> getHostSubpath();

        @OutputDirectory
        public abstract DirectoryProperty getOutputDirectory();

        @TaskAction
        public void extractNatives() {
            File outDir = getOutputDirectory().get().getAsFile();
            if (outDir.exists()) {
                File[] existing = outDir.listFiles();
                if (existing != null) {
                    for (File f : existing) {
                        if (f.isFile()) {
                            f.delete();
                        }
                    }
                }
            }
            outDir.mkdirs();
            String marker = "/native/" + getHostSubpath().get() + "/";
            for (File file : getRuntimeClasspath().getFiles()) {
                if (!file.isFile() || !file.getName().endsWith(".jar")) {
                    continue;
                }
                try (JarFile jar = new JarFile(file)) {
                    Enumeration<JarEntry> entries = jar.entries();
                    while (entries.hasMoreElements()) {
                        JarEntry entry = entries.nextElement();
                        if (entry.isDirectory()) {
                            continue;
                        }
                        String rawName = entry.getName();
                        String normalizedName = rawName.startsWith("/") ? rawName : "/" + rawName;
                        int markerIdx = normalizedName.indexOf(marker);
                        if (markerIdx < 0) {
                            continue;
                        }
                        String leaf = normalizedName.substring(markerIdx + marker.length());
                        if (leaf.contains("/")
                            || !(leaf.endsWith(".dylib") || leaf.endsWith(".so") || leaf.endsWith(".dll"))) {
                            continue;
                        }
                        File dst = new File(outDir, leaf);
                        try (InputStream in = jar.getInputStream(entry)) {
                            Files.copy(in, dst.toPath(), StandardCopyOption.REPLACE_EXISTING);
                        }
                    }
                } catch (IOException e) {
                    throw new GradleException("Failed to extract host JNI natives from " + file, e);
                }
            }
        }
    }

    public static void configureHostTestDependencyNatives(
        Project project,
        boolean jvmFfiEnabled,
        String ffiName
    ) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        boolean isWindowsHost = os.contains("windows");
        boolean isMacHost = os.contains("mac");
        String hostPlatform = isWindowsHost ? "windows" : (isMacHost ? "macos" : "linux");
        String archRaw = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String hostArchitecture = ("aarch64".equals(archRaw) || "arm64".equals(archRaw)) ? "aarch64" : "x86_64";
        String hostSubpath = hostPlatform + "-" + hostArchitecture;

        TaskProvider<ExtractHostTestDependencyNativesTask> extractTask = project.getTasks().register(
            "extractHostTestDependencyNatives",
            ExtractHostTestDependencyNativesTask.class,
            task -> {
                task.setGroup("verification");
                task.setDescription("Extracts transitive host JNI shared libraries from jvmTestRuntimeClasspath JARs");
                org.gradle.api.artifacts.Configuration jvmTestRuntime =
                    project.getConfigurations().findByName("jvmTestRuntimeClasspath");
                if (jvmTestRuntime != null) {
                    task.getRuntimeClasspath().from(jvmTestRuntime);
                }
                task.getHostSubpath().set(hostSubpath);
                task.getOutputDirectory().set(project.getLayout().getBuildDirectory().dir("natives-deps"));
            }
        );

        project.getTasks().withType(Test.class)
            .matching(t -> "jvmTest".equals(t.getName()) || "testAndroidHostTest".equals(t.getName()))
            .configureEach(task -> {
                task.dependsOn(extractTask);
                String depsPath = project.getLayout().getBuildDirectory().dir("natives-deps").get().getAsFile().getAbsolutePath();
                if (jvmFfiEnabled
                    && isCurrentHostRequired(project)
                    && project.getTasks().getNames().contains("compile" + ffiName + "Jni")) {
                    task.dependsOn("compile" + ffiName + "Jni");
                    String localPath = project.getLayout().getBuildDirectory().dir("natives").get().getAsFile().getAbsolutePath();
                    task.systemProperty("java.library.path", localPath + File.pathSeparator + depsPath);
                } else {
                    task.systemProperty("java.library.path", depsPath);
                }
            });
    }

    public static String resolveCurrentHostSlug() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        boolean isWindowsHost = os.contains("windows");
        boolean isMacHost = os.contains("mac");
        String hostPlatform = isWindowsHost ? "windows" : (isMacHost ? "macos" : "linux");
        String archRaw = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String hostArchitecture;
        if ("aarch64".equals(archRaw) || "arm64".equals(archRaw)) {
            hostArchitecture = "aarch64";
        } else if ("amd64".equals(archRaw) || "x86_64".equals(archRaw)) {
            hostArchitecture = "x86_64";
        } else {
            throw new GradleException("Unsupported FFI host architecture: " + archRaw);
        }
        return hostPlatform + "-" + hostArchitecture;
    }

    public static String resolveCurrentHostNativeTarget() {
        return switch (resolveCurrentHostSlug()) {
            case "macos-aarch64" -> "macosArm64";
            case "linux-x86_64" -> "linuxX64";
            case "linux-aarch64" -> "linuxArm64";
            case "windows-x86_64" -> "mingwX64";
            default -> throw new GradleException("Unsupported FFI host slug: " + resolveCurrentHostSlug());
        };
    }

    public static List<String> resolveRequiredHostSlugs(Project project) {
        Object explicitHostsObj = project.findProperty("project.ffi.jvm.hosts");
        if (explicitHostsObj != null && !explicitHostsObj.toString().trim().isEmpty()) {
            List<String> explicit = new ArrayList<>();
            for (String token : explicitHostsObj.toString().split(",")) {
                String slug = token.trim();
                if (!slug.isEmpty()) {
                    validateHostSlug(slug);
                    if (!explicit.contains(slug)) {
                        explicit.add(slug);
                    }
                }
            }
            if (!explicit.isEmpty()) {
                return explicit;
            }
        }

        List<String> derived = new ArrayList<>();
        if (isProjectTargetEnabled(project, "macosArm64")) {
            derived.add("macos-aarch64");
        }
        if (isProjectTargetEnabled(project, "linuxX64")) {
            derived.add("linux-x86_64");
        }
        if (isProjectTargetEnabled(project, "linuxArm64")) {
            derived.add("linux-aarch64");
        }
        if (isProjectTargetEnabled(project, "mingwX64")) {
            derived.add("windows-x86_64");
        }
        if (!derived.isEmpty()) {
            return derived;
        }
        return List.of(resolveCurrentHostSlug());
    }

    public static boolean isCurrentHostRequired(Project project) {
        return resolveRequiredHostSlugs(project).contains(resolveCurrentHostSlug());
    }

    /// The desktop platforms whose payloads this machine builds besides its own: a Mac has a toolchain for each.
    private static List<String> crossHostSlugs(Project project) {
        String current = resolveCurrentHostSlug();
        return "macos-aarch64".equals(current)
            ? resolveRequiredHostSlugs(project).stream().filter(slug -> !slug.equals(current)).toList()
            : List.of();
    }

    private static String nativeTargetSuffix(String hostSlug) {
        return switch (hostSlug) {
            case "linux-x86_64" -> "LinuxX64";
            case "linux-aarch64" -> "LinuxArm64";
            case "windows-x86_64" -> "MingwX64";
            default -> "MacosArm64";
        };
    }

    /// What a compiler needs to build for one of `crossHostSlugs`: Kotlin/Native's clang for the named command,
    /// then the target and the sysroot Kotlin/Native links that platform with.
    private static List<String> crossCompiler(Project project, String hostSlug, String command, ExecOperations execOps) {
        File konanDataDir = project.getProviders().environmentVariable("KONAN_DATA_DIR").map(File::new)
            .getOrElse(new File(System.getProperty("user.home"), ".konan"));
        File konanDeps = project.getLayout().getBuildDirectory().dir("native-wrapper-dependencies").get().getAsFile();
        File llvm = ensureKonanDependency(project, "llvm-21-aarch64-macos-essentials-97", konanDataDir, konanDeps, execOps);
        String clang = new File(llvm, "bin/" + command).getAbsolutePath();
        if (hostSlug.startsWith("windows")) {
            File sysroot = ensureKonanDependency(project, "msys2-mingw-w64-x86_64-2", konanDataDir, konanDeps, execOps);
            return List.of(clang, "--target=x86_64-w64-mingw32", "--sysroot=" + sysroot.getAbsolutePath());
        }
        boolean isArm64 = hostSlug.endsWith("aarch64");
        String triple = isArm64 ? "aarch64-unknown-linux-gnu" : "x86_64-unknown-linux-gnu";
        File gcc = ensureKonanDependency(
            project, triple + (isArm64 ? "-gcc-8.3.0-glibc-2.25-kernel-4.9-2" : "-gcc-8.3.0-glibc-2.19-kernel-4.9-2"),
            konanDataDir, konanDeps, execOps
        );
        return List.of(clang, "--target=" + triple, "--gcc-toolchain=" + gcc.getAbsolutePath(),
            "--sysroot=" + new File(gcc, triple + "/sysroot").getAbsolutePath());
    }

    private static void validateHostSlug(String hostSlug) {
        switch (hostSlug) {
            case "macos-aarch64", "linux-x86_64", "linux-aarch64", "windows-x86_64" -> {}
            default -> throw new GradleException(
                "Unsupported project.ffi.jvm.hosts entry '" + hostSlug
                    + "' (expected macos-aarch64, linux-x86_64, linux-aarch64, or windows-x86_64)"
            );
        }
    }

    public static TaskProvider<ExecTask> registerNativeWrapperTask(
        Project project,
        String ffiName,
        String ffiWrapperBase,
        String konanTargetName,
        String targetCapitalized,
        File konanDataDir
    ) {
        TaskProvider<ExecTask> debugTask = registerNativeWrapperVariantTask(
            project, ffiName, ffiWrapperBase, konanTargetName, targetCapitalized, konanDataDir, true
        );
        TaskProvider<ExecTask> releaseTask = registerNativeWrapperVariantTask(
            project, ffiName, ffiWrapperBase, konanTargetName, targetCapitalized, konanDataDir, false
        );
        String wrapperTaskName = "compile" + ffiName + "WrapperFor" + targetCapitalized;
        return project.getTasks().register(wrapperTaskName, ExecTask.class, task -> {
            task.setGroup("build");
            task.setDescription("Stages compiled native C/C++ wrapper static libraries for " + konanTargetName);
            task.dependsOn(debugTask, releaseTask);
            File releaseDir = project.getLayout().getBuildDirectory().dir("cinterop-targets/" + konanTargetName + "/release").get().getAsFile();
            File outDir = project.getLayout().getBuildDirectory().dir("cinterop-targets/" + konanTargetName).get().getAsFile();
            task.getInputs().dir(releaseDir);
            if (konanTargetName.startsWith("linux")) {
                task.getOutputs().file(new File(outDir, "native-archive-verification.json"));
            }
            task.getOutputs().dir(outDir);
            task.doLast(t -> {
                outDir.mkdirs();
                File[] builtFiles = releaseDir.listFiles(f -> f.isFile() && (f.getName().endsWith(".a") || f.getName().endsWith(".json")));
                if (builtFiles == null || builtFiles.length == 0) {
                    throw new GradleException("No compiled release wrapper archives found in " + releaseDir);
                }
                for (File built : builtFiles) {
                    try {
                        Files.copy(built.toPath(), new File(outDir, built.getName()).toPath(), StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException e) {
                        throw new GradleException("Failed to stage native wrapper artifact " + built, e);
                    }
                }
            });
        });
    }

    private static TaskProvider<ExecTask> registerNativeWrapperVariantTask(
        Project project,
        String ffiName,
        String ffiWrapperBase,
        String konanTargetName,
        String targetCapitalized,
        File konanDataDir,
        boolean isDebug
    ) {
        Project rootProject = project.getRootProject();
        String variantCap = isDebug ? "Debug" : "Release";
        String variantLower = isDebug ? "debug" : "release";
        String wrapperTaskName = "compile" + ffiName + "Wrapper" + variantCap + "For" + targetCapitalized;
        return project.getTasks().register(wrapperTaskName, ExecTask.class, task -> {
            task.setGroup("build");
            task.setDescription("Compiles " + variantLower + " native C/C++ wrapper sources into static libraries for " + konanTargetName);
            File cinteropDir = project.file("src/native/interop/cinterop");
            File outDir = project.getLayout().getBuildDirectory().dir("cinterop-targets/" + konanTargetName + "/" + variantLower).get().getAsFile();
            File outFile = new File(outDir, ffiWrapperBase + ".a");
            task.getInputs().files(project.fileTree(cinteropDir, spec -> spec.include("*.c", "*.cpp", "*.S", "*.s", "*.h", "*.hpp")));
            task.getInputs().files(project.fileTree(cinteropDir, spec -> spec.include("targets/" + konanTargetName + "/*.o", "targets/" + konanTargetName + "/*.obj")));
            if (konanTargetName.startsWith("android")) {
                task.getInputs().property("androidNativeApiLevel", KOTLIN_NATIVE_ANDROID_API);
                task.getInputs().property("androidArm64BranchProtection", konanTargetName.contains("arm64") ? "standard" : "none");
            }
            if (konanTargetName.startsWith("linux")) {
                task.getInputs().dir(rootProject.file("buildSrc/src/main/java"));
                task.getOutputs().file(new File(outDir, "native-archive-verification.json"));
            }
            task.getOutputs().dir(outDir);

            task.doLast(t -> {
                outDir.mkdirs();
                if (outFile.exists()) {
                    outFile.delete();
                }
                if (konanTargetName.startsWith("linux")) {
                    new File(outDir, "native-archive-verification.json").delete();
                }
                boolean isArm64Target = konanTargetName.contains("arm64");
                boolean isX64Target = konanTargetName.contains("x64") || konanTargetName.contains("x86_64");
                List<File> asmSources = collectMatchingAsmSources(cinteropDir, isArm64Target, isX64Target);
                List<File> prebuiltObjs = collectPrebuiltObjects(cinteropDir, konanTargetName);
                List<File> wrapperSources = new ArrayList<>(
                    project.fileTree(cinteropDir, spec -> spec.include("*_wrapper.c", "*_wrapper.cpp")).getFiles()
                );
                wrapperSources.sort((a, b) -> a.getName().compareTo(b.getName()));
                if (wrapperSources.isEmpty()) {
                    File singleC = new File(cinteropDir, ffiWrapperBase + ".c");
                    File singleCpp = new File(cinteropDir, ffiWrapperBase + ".cpp");
                    if (singleC.isFile()) {
                        wrapperSources.add(singleC);
                    } else if (singleCpp.isFile()) {
                        wrapperSources.add(singleCpp);
                    }
                }
                if (wrapperSources.isEmpty() && asmSources.isEmpty() && prebuiltObjs.isEmpty()) {
                    throw new GradleException("No native wrapper C/C++/ASM sources found in " + cinteropDir);
                }
                File konanDeps = project.getLayout().getBuildDirectory().dir("native-wrapper-dependencies").get().getAsFile();
                String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
                boolean isMac = os.contains("mac");
                boolean isLinux = os.contains("linux");
                boolean isWindows = os.contains("windows");
                ExecOperations execOps = task.getExecOperations();
                List<File> allObjFiles = new ArrayList<>();
                List<File> asmObjFiles = new ArrayList<>();

                for (int i = 0; i < asmSources.size(); i++) {
                    File asmFile = asmSources.get(i);
                    String asmName = asmFile.getName();
                    int dotIdx = asmName.lastIndexOf('.');
                    String asmStem = dotIdx > 0 ? asmName.substring(0, dotIdx) : asmName;
                    File asmObj = new File(outDir, "asm_" + i + "_" + asmStem + ".o");
                    if (compileSingleNativeObject(
                        project, konanTargetName, konanDataDir, konanDeps,
                        isDebug, isMac, isLinux, isWindows, execOps, asmFile, asmObj
                    ) && asmObj.isFile()) {
                        asmObjFiles.add(asmObj);
                    }
                }

                // What goes into the project's own archive beside a wrapper: the assembly just assembled,
                // and the objects the crate ships already assembled for this target.
                List<File> linkedObjFiles = new ArrayList<>(asmObjFiles);
                linkedObjFiles.addAll(prebuiltObjs);

                for (File srcFile : wrapperSources) {
                    String srcName = srcFile.getName();
                    int dotIdx = srcName.lastIndexOf('.');
                    String stemBase = dotIdx > 0 ? srcName.substring(0, dotIdx) : srcName;
                    File tempObj = new File(outDir, stemBase + ".o");
                    File stemArchive = new File(outDir, stemBase + ".a");
                    if (stemArchive.exists()) {
                        stemArchive.delete();
                    }

                    boolean compiledLocally = compileSingleNativeObject(
                        project, konanTargetName, konanDataDir, konanDeps,
                        isDebug, isMac, isLinux, isWindows, execOps, srcFile, tempObj
                    );
                    if (compiledLocally) {
                        List<File> archiveObjs = new ArrayList<>();
                        archiveObjs.add(tempObj);
                        if (stemBase.equals(ffiWrapperBase) || wrapperSources.size() == 1) {
                            archiveObjs.addAll(linkedObjFiles);
                        }
                        archiveNativeObjects(
                            project, konanTargetName, konanDataDir, konanDeps,
                            isMac, isLinux, isWindows, execOps, stemArchive, archiveObjs
                        );
                    } else {
                        copyPrebuilt(
                            project,
                            konanTargetName.startsWith("mingw") ? "mingw_x64" : konanTargetName,
                            stemBase,
                            stemArchive
                        );
                    }

                    if (!stemArchive.exists() || stemArchive.length() == 0L) {
                        throw new GradleException(
                            "compile" + ffiName + "Wrapper" + variantCap + " failed: output library does not exist for " + konanTargetName + " at " + stemArchive
                        );
                    }
                    if (tempObj.exists()) {
                        allObjFiles.add(tempObj);
                    }
                }

                if (!outFile.exists()) {
                    if (wrapperSources.isEmpty() && !linkedObjFiles.isEmpty()) {
                        archiveNativeObjects(
                            project, konanTargetName, konanDataDir, konanDeps,
                            isMac, isLinux, isWindows, execOps, outFile, linkedObjFiles
                        );
                    } else if (!wrapperSources.isEmpty()) {
                        if (wrapperSources.size() > 1 && !linkedObjFiles.isEmpty() && !allObjFiles.isEmpty()) {
                            List<File> combinedObjs = new ArrayList<>();
                            combinedObjs.add(allObjFiles.get(0));
                            combinedObjs.addAll(linkedObjFiles);
                            archiveNativeObjects(
                                project, konanTargetName, konanDataDir, konanDeps,
                                isMac, isLinux, isWindows, execOps, outFile, combinedObjs
                            );
                        } else {
                            File firstArchive = new File(outDir, wrapperSources.get(0).getName().replaceFirst("\\.[^.]+$", ".a"));
                            if (firstArchive.exists()) {
                                try {
                                    Files.copy(firstArchive.toPath(), outFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                                } catch (IOException e) {
                                    throw new GradleException("Failed to create primary wrapper archive " + outFile, e);
                                }
                            }
                        }
                    }
                }
                for (File obj : allObjFiles) {
                    obj.delete();
                }
                for (File obj : asmObjFiles) {
                    obj.delete();
                }
            });
        });
    }

    public static TaskProvider<Sync> registerJniTasks(
        Project project,
        String ffiName,
        String ffiNameLower,
        String projectNamespace
    ) {
        String projectNsPath = projectNamespace.replace('.', '/');
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        boolean isWindowsHost = os.contains("windows");
        boolean isMacHost = os.contains("mac");

        String hostSlug = resolveCurrentHostSlug();
        TaskProvider<ExecTask> compileFfiJniDebug = registerJniVariantTask(project, ffiName, ffiNameLower, hostSlug, true);
        TaskProvider<ExecTask> compileFfiJniRelease = registerJniVariantTask(project, ffiName, ffiNameLower, hostSlug, false);
        List<String> crossSlugs = crossHostSlugs(project);
        List<TaskProvider<ExecTask>> compileCrossJni = new ArrayList<>();
        for (String slug : crossSlugs) {
            compileCrossJni.add(registerJniVariantTask(project, ffiName, ffiNameLower, slug, true));
            compileCrossJni.add(registerJniVariantTask(project, ffiName, ffiNameLower, slug, false));
        }

        TaskProvider<ExecTask> compileFfiJni = project.getTasks().register("compile" + ffiName + "Jni", ExecTask.class, task -> {
            task.setGroup("build");
            task.setDescription("Stages compiled release JNI shared library for JVM JNI binding");
            task.dependsOn(compileFfiJniDebug, compileFfiJniRelease);
            File releaseDir = project.getLayout().getBuildDirectory().dir("natives/release").get().getAsFile();
            File outDir = project.getLayout().getBuildDirectory().dir("natives").get().getAsFile();
            task.getInputs().dir(releaseDir);
            task.getOutputs().dir(outDir);
            task.doLast(t -> {
                outDir.mkdirs();
                String libName = isWindowsHost
                    ? ffiNameLower + "_jni.dll"
                    : (isMacHost ? "lib" + ffiNameLower + "_jni.dylib" : "lib" + ffiNameLower + "_jni.so");
                File srcLib = new File(releaseDir, libName);
                File dstLib = new File(outDir, libName);
                if (!srcLib.isFile() || srcLib.length() == 0L) {
                    throw new GradleException("Missing compiled release JNI artifact: " + srcLib);
                }
                try {
                    Files.copy(srcLib.toPath(), dstLib.toPath(), StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException e) {
                    throw new GradleException("Failed to stage release JNI artifact to " + dstLib, e);
                }
            });
        });

        boolean currentHostRequired = isCurrentHostRequired(project);

        project.getTasks().register("stageHostJniPayload", Sync.class, task -> {
            task.setGroup("build");
            task.setDescription("Stages the debug and release JNI shared libraries this machine builds into build/generated/ffi-payloads/jni");
            task.dependsOn(compileCrossJni);
            task.from(project.getLayout().getBuildDirectory().dir("natives-cross"), spec -> crossSlugs.forEach(slug -> spec.include(slug + "/**")));
            if (currentHostRequired) {
                task.dependsOn(compileFfiJni);
                task.from(project.getLayout().getBuildDirectory().dir("natives/release"), spec -> {
                    spec.include("*.so", "*.dll", "*.dylib");
                    spec.into(hostSlug);
                });
                task.from(project.getLayout().getBuildDirectory().dir("natives/debug"), spec -> {
                    spec.include("*.so", "*.dll", "*.dylib");
                    spec.into(hostSlug + "/debug");
                });
            }
            task.into(project.getLayout().getBuildDirectory().dir("generated/ffi-payloads/jni"));
        });

        TaskProvider<Sync> packageFfiJni = project.getTasks().register("package" + ffiName + "Jni", Sync.class, task -> {
            task.dependsOn(compileCrossJni);
            task.from(project.getLayout().getBuildDirectory().dir("natives-cross"), spec -> {
                crossSlugs.forEach(slug -> spec.include(slug + "/**"));
                spec.into(projectNsPath + "/native");
            });
            if (currentHostRequired) {
                task.dependsOn(compileFfiJni);
                task.from(project.getLayout().getBuildDirectory().dir("natives/release"), spec -> {
                    spec.include("*.so", "*.dll", "*.dylib");
                    spec.into(projectNsPath + "/native/" + hostSlug);
                });
                task.from(project.getLayout().getBuildDirectory().dir("natives/debug"), spec -> {
                    spec.include("*.so", "*.dll", "*.dylib");
                    spec.into(projectNsPath + "/native/" + hostSlug + "/debug");
                });
                task.from(project.getLayout().getBuildDirectory().dir("jni-distribution"), spec -> {
                    spec.exclude(hostSlug + "/**");
                    crossSlugs.forEach(slug -> spec.exclude(slug + "/**"));
                    spec.into(projectNsPath + "/native");
                });
            } else {
                task.from(project.getLayout().getBuildDirectory().dir("jni-distribution"), spec -> {
                    crossSlugs.forEach(slug -> spec.exclude(slug + "/**"));
                    spec.into(projectNsPath + "/native");
                });
            }
            task.into(project.getLayout().getBuildDirectory().dir("generated/jniResources"));
        });

        project.getTasks().register("verifyJniDistribution", task -> {
            task.dependsOn(packageFfiJni);
            task.doLast(t -> {
                File root = project.getLayout().getBuildDirectory()
                    .dir("generated/jniResources/" + projectNsPath + "/native").get().getAsFile();
                for (String slug : resolveRequiredHostSlugs(project)) {
                    String relRelease = jniPayloadForHostSlug(slug, ffiNameLower);
                    File releaseLib = new File(root, relRelease);
                    if (!releaseLib.isFile() || releaseLib.length() == 0L) {
                        throw new GradleException("Missing release JNI payload: " + relRelease);
                    }
                    String relDebug = jniDebugPayloadForHostSlug(slug, ffiNameLower);
                    File debugLib = new File(root, relDebug);
                    if (!debugLib.isFile() || debugLib.length() == 0L) {
                        throw new GradleException("Missing debug JNI payload: " + relDebug);
                    }
                }
            });
        });

        return packageFfiJni;
    }

    private static boolean isProjectTargetEnabled(Project project, String targetName) {
        Object raw = project.findProperty("project.target." + targetName);
        if (raw == null) {
            return true;
        }
        return !"false".equalsIgnoreCase(raw.toString().trim());
    }

    private static String jniLibNameForHostSlug(String hostSlug, String ffiNameLower) {
        return switch (hostSlug) {
            case "macos-aarch64" -> "lib" + ffiNameLower + "_jni.dylib";
            case "linux-x86_64", "linux-aarch64" -> "lib" + ffiNameLower + "_jni.so";
            case "windows-x86_64" -> ffiNameLower + "_jni.dll";
            default -> throw new GradleException(
                "Unsupported project.ffi.jvm.hosts entry '" + hostSlug
                    + "' (expected macos-aarch64, linux-x86_64, linux-aarch64, or windows-x86_64)"
            );
        };
    }

    private static String jniPayloadForHostSlug(String hostSlug, String ffiNameLower) {
        return hostSlug + "/" + jniLibNameForHostSlug(hostSlug, ffiNameLower);
    }

    private static String jniDebugPayloadForHostSlug(String hostSlug, String ffiNameLower) {
        return hostSlug + "/debug/" + jniLibNameForHostSlug(hostSlug, ffiNameLower);
    }

    private static List<String> resolveWindowsJniLinkFlags(Project project) {
        java.util.LinkedHashSet<String> flags = new java.util.LinkedHashSet<>();
        flags.add("-lws2_32");
        Object extraObj = project.findProperty("project.ffi.jvm.windowsLibraries");
        if (extraObj != null) {
            for (String raw : extraObj.toString().split(",")) {
                String token = raw.trim();
                if (token.isEmpty()) {
                    continue;
                }
                if (token.startsWith("-l")) {
                    flags.add(token);
                } else if (token.toLowerCase(Locale.ROOT).endsWith(".lib")) {
                    flags.add("-l" + token.substring(0, token.length() - 4));
                } else {
                    flags.add("-l" + token);
                }
            }
        }
        return new ArrayList<>(flags);
    }

    private static TaskProvider<ExecTask> registerJniVariantTask(
        Project project,
        String ffiName,
        String ffiNameLower,
        String hostSlug,
        boolean isDebug
    ) {
        boolean isCross = !hostSlug.equals(resolveCurrentHostSlug());
        boolean isWindowsHost = hostSlug.startsWith("windows");
        boolean isMacHost = hostSlug.startsWith("macos");
        String variantCap = isDebug ? "Debug" : "Release";
        String variantLower = isDebug ? "debug" : "release";
        String jvmMainCDir = IdeSourceSetSupport.sourceSetDir("jvmMain") + "/c/";
        String taskName = "compile" + ffiName + "Jni" + variantCap + (isCross ? "For" + nativeTargetSuffix(hostSlug) : "");
        return project.getTasks().register(taskName, ExecTask.class, task -> {
            task.setGroup("build");
            task.setDescription("Compiles " + variantLower + " JNI C sources into a shared library for JVM JNI binding");
            File cDir = project.file(jvmMainCDir);
            File cinteropDir = project.file("src/native/interop/cinterop");
            File outDir = project.getLayout().getBuildDirectory()
                .dir(isCross ? "natives-cross/" + hostSlug + (isDebug ? "/debug" : "") : "natives/" + variantLower).get().getAsFile();
            File handedOver = project.getLayout().getBuildDirectory().file("jni-distribution/" + (isDebug
                ? jniDebugPayloadForHostSlug(hostSlug, ffiNameLower) : jniPayloadForHostSlug(hostSlug, ffiNameLower))).get().getAsFile();
            task.getInputs().files(handedOver);
            task.getInputs().files(project.fileTree(jvmMainCDir, spec -> spec.include("*.c", "*.S", "*.s", "*.h")));
            task.getInputs().files(project.fileTree("src/native/interop/cinterop", spec -> spec.include("*.h", "*.S", "*.s")));
            task.getInputs().files(project.fileTree("src/native/interop/cinterop", spec -> spec.include("targets/*/*.o", "targets/*/*.obj")));
            task.getOutputs().dir(outDir);

            task.doLast(t -> {
                outDir.mkdirs();
                String javaHome = System.getProperty("java.home");
                if (javaHome == null || javaHome.isEmpty()) {
                    javaHome = System.getenv("JAVA_HOME");
                }
                String libName;
                String osInclude;
                if (isWindowsHost) {
                    libName = ffiNameLower + "_jni.dll";
                    osInclude = "win32";
                } else if (isMacHost) {
                    libName = "lib" + ffiNameLower + "_jni.dylib";
                    osInclude = "darwin";
                } else {
                    libName = "lib" + ffiNameLower + "_jni.so";
                    osInclude = "linux";
                }
                File outFile = new File(outDir, libName);
                File javaInclude = new File(javaHome != null ? javaHome : "", "include");
                // This machine's JDK has the jni_md.h every Unix JDK has. Windows differs in how a function is exported.
                File javaOsInclude = new File(javaInclude, isCross ? "darwin" : osInclude);
                if (outFile.exists() && !outFile.delete()) {
                    throw new GradleException("Cannot remove old JNI artifact: " + outFile);
                }
                if (handedOver.isFile()) {
                    try {
                        Files.copy(handedOver.toPath(), outFile.toPath());
                    } catch (IOException e) {
                        throw new GradleException("Failed to take the JNI artifact built elsewhere: " + handedOver, e);
                    }
                    return;
                }
                List<String> clang = isCross ? crossCompiler(project, hostSlug, "clang", task.getExecOperations()) : List.of("clang");
                if (!new File(javaInclude, "jni.h").isFile() || !new File(javaOsInclude, "jni_md.h").isFile()) {
                    throw new GradleException("JNI headers are required at " + javaInclude + " and " + javaOsInclude);
                }
                File[] cSources = cDir.listFiles((d, name) -> name.endsWith(".c"));
                if (cSources == null || cSources.length == 0) {
                    throw new GradleException("No JNI C sources found in " + cDir);
                }
                java.util.Arrays.sort(cSources, java.util.Comparator.comparing(File::getName));
                boolean hostIsArm64 = hostSlug.endsWith("aarch64");
                boolean hostIsX64 = !hostIsArm64;
                List<File> asmSources = new ArrayList<>();
                asmSources.addAll(collectMatchingAsmSources(cDir, hostIsArm64, hostIsX64));
                asmSources.addAll(collectMatchingAsmSources(cinteropDir, hostIsArm64, hostIsX64));
                List<File> asmObjs = new ArrayList<>();
                try {
                    for (int i = 0; i < asmSources.size(); i++) {
                        File asmSrc = asmSources.get(i);
                        File asmObj = new File(outDir, "jni_asm_" + i + ".o");
                        List<String> asmCmd = new ArrayList<>(clang);
                        if (!isWindowsHost) {
                            asmCmd.add("-fPIC");
                        }
                        if (isDebug) {
                            asmCmd.add("-g");
                        }
                        asmCmd.add("-I" + cDir.getAbsolutePath());
                        if (cinteropDir.isDirectory()) {
                            asmCmd.add("-I" + cinteropDir.getAbsolutePath());
                        }
                        asmCmd.addAll(List.of("-c", asmSrc.getAbsolutePath(), "-o", asmObj.getAbsolutePath()));
                        task.getExecOperations().exec(s -> s.commandLine(asmCmd)).assertNormalExitValue();
                        asmObjs.add(asmObj);
                    }
                    List<String> cmd = new ArrayList<>(clang);
                    cmd.add("-shared");
                    if (isCross) {
                        cmd.add("-fuse-ld=lld");
                        if (isWindowsHost) {
                            cmd.add("-static");
                            cmd.add("-DJNIEXPORT=__declspec(dllexport)");
                        }
                    }
                    if (!isWindowsHost) {
                        cmd.add("-fPIC");
                        cmd.add("-fvisibility=hidden");
                    }
                    if (isDebug) {
                        cmd.add("-O0");
                        cmd.add("-g");
                    } else {
                        cmd.add("-O2");
                        cmd.add("-DNDEBUG");
                        if (!isWindowsHost) {
                            cmd.add(isMacHost ? "-Wl,-x" : "-Wl,--strip-debug");
                        }
                    }
                    cmd.add("-I" + javaInclude.getAbsolutePath());
                    cmd.add("-I" + javaOsInclude.getAbsolutePath());
                    cmd.add("-I" + cDir.getAbsolutePath());
                    if (cinteropDir.isDirectory()) {
                        cmd.add("-I" + cinteropDir.getAbsolutePath());
                    }
                    for (File cSrc : cSources) {
                        cmd.add(cSrc.getAbsolutePath());
                    }
                    for (File asmObj : asmObjs) {
                        cmd.add(asmObj.getAbsolutePath());
                    }
                    for (File prebuiltObj : collectPrebuiltObjects(
                        cinteropDir, hostKonanTargetName(isWindowsHost, isMacHost, hostIsArm64, hostIsX64)
                    )) {
                        cmd.add(prebuiltObj.getAbsolutePath());
                    }
                    cmd.add("-o");
                    cmd.add(outFile.getAbsolutePath());
                    if (isWindowsHost) {
                        cmd.addAll(resolveWindowsJniLinkFlags(project));
                    } else if (!isMacHost) {
                        cmd.add("-lm");
                    }
                    task.getExecOperations().exec(s -> s.commandLine(cmd)).assertNormalExitValue();
                } finally {
                    for (File asmObj : asmObjs) {
                        asmObj.delete();
                    }
                }
                if (!outFile.isFile() || outFile.length() == 0L) {
                    throw new GradleException("JNI compiler produced no artifact: " + outFile);
                }
            });
        });
    }

    public static TaskProvider<AndroidJniCompileTask> registerAndroidJniTask(
        Project project,
        String ffiName,
        String ffiNameLower,
        boolean nativeFfiEnabled,
        boolean nativeFfiCompileWrapper,
        File konanDataDir
    ) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        boolean isWindowsHost = os.contains("windows");
        boolean isMacHost = os.contains("mac");

        TaskProvider<AndroidJniCompileTask> debugTask = registerAndroidJniVariantTask(
            project, ffiName, ffiNameLower, nativeFfiEnabled, nativeFfiCompileWrapper, konanDataDir, isWindowsHost, isMacHost, true
        );
        TaskProvider<AndroidJniCompileTask> releaseTask = registerAndroidJniVariantTask(
            project, ffiName, ffiNameLower, nativeFfiEnabled, nativeFfiCompileWrapper, konanDataDir, isWindowsHost, isMacHost, false
        );

        return project.getTasks().register("compileAndroidJni", AndroidJniCompileTask.class, task -> {
            task.setGroup("build");
            task.setDescription("Stages compiled release Android JNI shared libraries");
            task.dependsOn(debugTask, releaseTask);
            task.getInputs().dir(releaseTask.flatMap(AndroidJniCompileTask::getNativeDirectory));
            task.getNativeDirectory().set(project.getLayout().getBuildDirectory().dir("android-jni"));
            task.doLast(t -> {
                File releaseRoot = releaseTask.get().getNativeDirectory().get().getAsFile();
                File outRoot = task.getNativeDirectory().get().getAsFile();
                for (String abi : List.of("arm64-v8a", "x86_64")) {
                    File src = new File(releaseRoot, abi + "/lib" + ffiNameLower + "_jni.so");
                    File dst = new File(outRoot, abi + "/lib" + ffiNameLower + "_jni.so");
                    if (!src.isFile() || src.length() == 0L) {
                        throw new GradleException("Missing compiled release Android JNI library: " + src);
                    }
                    dst.getParentFile().mkdirs();
                    try {
                        Files.copy(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException e) {
                        throw new GradleException("Failed to stage Android JNI library to " + dst, e);
                    }
                }
            });
        });
    }

    private static TaskProvider<AndroidJniCompileTask> registerAndroidJniVariantTask(
        Project project,
        String ffiName,
        String ffiNameLower,
        boolean nativeFfiEnabled,
        boolean nativeFfiCompileWrapper,
        File konanDataDir,
        boolean isWindowsHost,
        boolean isMacHost,
        boolean isDebug
    ) {
        String variantCap = isDebug ? "Debug" : "Release";
        String variantLower = isDebug ? "debug" : "release";
        String jvmMainCDir = IdeSourceSetSupport.sourceSetDir("jvmMain") + "/c/";
        Object minSdkProp = project.findProperty("android.minSdk");
        String configuredMinSdk = minSdkProp != null ? minSdkProp.toString().trim() : "24";
        return project.getTasks().register("compileAndroidJni" + variantCap, AndroidJniCompileTask.class, task -> {
            task.setGroup("build");
            task.setDescription("Compiles " + variantLower + " Android JNI C sources into shared libraries");
            if (nativeFfiEnabled && nativeFfiCompileWrapper) {
                for (String androidNativeCap : List.of("AndroidNativeArm64", "AndroidNativeX64")) {
                    String wrapperTask = "compile" + ffiName + "Wrapper" + variantCap + "For" + androidNativeCap;
                    if (project.getTasks().getNames().contains(wrapperTask)) {
                        task.dependsOn(wrapperTask);
                    }
                }
            }
            task.getInputs().property("androidMinSdk", configuredMinSdk);
            task.getInputs().property("androidArm64BranchProtection", "standard");
            task.getInputs().property("androidLinkLibs", "-lm");
            task.getInputs().files(project.fileTree(jvmMainCDir, spec -> spec.include("*.c", "*.S", "*.s", "*.h")));
            task.getInputs().files(project.fileTree("src/native/interop/cinterop", spec -> spec.include("*.h", "*.S", "*.s")));
            task.getInputs().files(project.fileTree("src/native/interop/cinterop", spec -> spec.include("targets/*/*.o", "targets/*/*.obj")));
            task.getNativeDirectory().set(project.getLayout().getBuildDirectory().dir("android-jni-" + variantLower));
            task.doLast(t -> {
                if (isWindowsHost) {
                    throw new GradleException("Build Android JNI payloads on the coordinated macOS or Linux host");
                }
                String host = isMacHost ? "osx" : "linux";
                String depName = "target-toolchain-2-" + host + "-android_ndk";
                File compilerDeps = new File(konanDataDir, "dependencies");
                File compilerReceipt = new File(compilerDeps, ".extracted");
                File compilerDir = new File(compilerDeps, depName);
                File ndk;
                if (isReceiptExtracted(compilerReceipt, depName, compilerDir)) {
                    ndk = compilerDir;
                } else {
                    ndk = project.getLayout().getBuildDirectory()
                        .dir("native-wrapper-dependencies/" + depName).get().getAsFile();
                }
                File cDir = project.file(jvmMainCDir);
                File cinteropDir = project.file("src/native/interop/cinterop");
                File[] cSources = cDir.listFiles((d, name) -> name.endsWith(".c"));
                if (cSources == null || cSources.length == 0) {
                    throw new GradleException("No JNI C sources found in " + cDir);
                }
                java.util.Arrays.sort(cSources, java.util.Comparator.comparing(File::getName));
                Object minSdkObj = project.findProperty("android.minSdk");
                String api = minSdkObj != null ? minSdkObj.toString().trim() : "24";
                String[][] abis = new String[][] {
                    { "arm64-v8a", "aarch64-linux-android" },
                    { "x86_64", "x86_64-linux-android" }
                };
                for (String[] pair : abis) {
                    String abi = pair[0];
                    String triple = pair[1];
                    File compiler = new File(ndk, "bin/" + triple + api + "-clang");
                    if (!compiler.exists()) {
                        throw new GradleException("Missing Android JNI compiler " + compiler);
                    }
                    File output = new File(task.getNativeDirectory().get().getAsFile(), abi + "/lib" + ffiNameLower + "_jni.so");
                    output.getParentFile().mkdirs();
                    boolean abiIsArm64 = "arm64-v8a".equals(abi);
                    boolean abiIsX64 = "x86_64".equals(abi);
                    List<File> asmSources = new ArrayList<>();
                    asmSources.addAll(collectMatchingAsmSources(cDir, abiIsArm64, abiIsX64));
                    asmSources.addAll(collectMatchingAsmSources(cinteropDir, abiIsArm64, abiIsX64));
                    List<File> asmObjs = new ArrayList<>();
                    try {
                        for (int i = 0; i < asmSources.size(); i++) {
                            File asmSrc = asmSources.get(i);
                            File asmObj = new File(output.getParentFile(), "jni_asm_" + i + ".o");
                            List<String> asmCmd = new ArrayList<>();
                            asmCmd.add(compiler.getAbsolutePath());
                            asmCmd.add("--sysroot=" + new File(ndk, "sysroot").getAbsolutePath());
                            asmCmd.add("-fPIC");
                            if (abiIsArm64) {
                                asmCmd.add("-mbranch-protection=standard");
                            }
                            if (isDebug) {
                                asmCmd.add("-g");
                            }
                            asmCmd.add("-I" + cDir.getAbsolutePath());
                            if (cinteropDir.isDirectory()) {
                                asmCmd.add("-I" + cinteropDir.getAbsolutePath());
                            }
                            asmCmd.addAll(List.of("-c", asmSrc.getAbsolutePath(), "-o", asmObj.getAbsolutePath()));
                            task.getExecOperations().exec(s -> s.commandLine(asmCmd)).assertNormalExitValue();
                            asmObjs.add(asmObj);
                        }
                        List<String> cmd = new ArrayList<>();
                        cmd.add(compiler.getAbsolutePath());
                        cmd.add("--sysroot=" + new File(ndk, "sysroot").getAbsolutePath());
                        cmd.addAll(List.of("-shared", "-fPIC", "-fvisibility=hidden"));
                        if (abiIsArm64) {
                            cmd.add("-mbranch-protection=standard");
                        }
                        if (isDebug) {
                            cmd.addAll(List.of("-O0", "-g"));
                        } else {
                            cmd.addAll(List.of("-O2", "-DNDEBUG", "-Wl,--strip-debug"));
                        }
                        cmd.addAll(List.of("-Wall", "-Wextra", "-Werror", "-Wl,-z,max-page-size=16384"));
                        cmd.add("-I" + cDir.getAbsolutePath());
                        if (cinteropDir.isDirectory()) {
                            cmd.add("-I" + cinteropDir.getAbsolutePath());
                        }
                        for (File cSrc : cSources) {
                            cmd.add(cSrc.getAbsolutePath());
                        }
                        for (File asmObj : asmObjs) {
                            cmd.add(asmObj.getAbsolutePath());
                        }
                        for (File prebuiltObj : collectPrebuiltObjects(cinteropDir, abiIsArm64 ? "android_arm64" : "android_x64")) {
                            cmd.add(prebuiltObj.getAbsolutePath());
                        }
                        cmd.addAll(List.of("-o", output.getAbsolutePath(), "-lm"));
                        task.getExecOperations().exec(s -> s.commandLine(cmd)).assertNormalExitValue();
                    } finally {
                        for (File asmObj : asmObjs) {
                            asmObj.delete();
                        }
                    }
                }
            });
        });
    }

    public static TaskProvider<Sync> registerNapiTasks(
        Project project,
        String ffiName,
        String ffiNameLower,
        String ffiNapiDir,
        String ffiNpmPackage,
        String nodeVersion,
        Provider<String> nodeExecutable
    ) {
        Project rootProject = project.getRootProject();
        File addonDirectory = rootProject.file(ffiNapiDir);
        String hostSlug = resolveCurrentHostSlug();
        boolean currentHostRequired = isCurrentHostRequired(project);
        File prebuiltDirectory = project.getLayout().getBuildDirectory().dir("napi-distribution/" + hostSlug).get().getAsFile();
        TaskProvider<Exec> installNodeFfiHeaders = project.getTasks().register(
            "installNode" + ffiName + "Headers",
            Exec.class,
            task -> {
                task.setGroup("build");
                task.setDescription("Installs the N-API C++ header dependency with package scripts disabled.");
                task.dependsOn(rootProject.getTasks().named("kotlinNodeJsSetup"));
                task.setWorkingDir(addonDirectory);
                task.doFirst(t -> {
                    File node = new File(nodeExecutable.get());
                    File npm = System.getProperty("os.name", "").startsWith("Windows")
                        ? new File(node.getParentFile(), "node_modules/npm/bin/npm-cli.js")
                        : new File(node.getParentFile().getParentFile(), "lib/node_modules/npm/bin/npm-cli.js");
                    File scratch = project.getLayout().getBuildDirectory().dir("tmp/node-ffi-npm").get().getAsFile();
                    scratch.mkdirs();
                    task.environment("TMPDIR", scratch.getAbsolutePath());
                    task.environment("TMP", scratch.getAbsolutePath());
                    task.environment("TEMP", scratch.getAbsolutePath());
                    List<String> cmd = new ArrayList<>();
                    cmd.add(node.getAbsolutePath());
                    cmd.add(npm.getAbsolutePath());
                    cmd.add(new File(addonDirectory, "package-lock.json").isFile() ? "ci" : "install");
                    cmd.add("--ignore-scripts");
                    cmd.add("--omit=dev");
                    cmd.add("--no-audit");
                    cmd.add("--no-fund");
                    if (project.getGradle().getStartParameter().isOffline()) {
                        cmd.add("--offline");
                    }
                    task.commandLine(cmd);
                });
            }
        );

        TaskProvider<BuildToolTask> buildNodeFfiDebug = project.getTasks().register(
            "buildNode" + ffiName + "Debug",
            BuildToolTask.class,
            task -> {
                task.setGroup("build");
                task.setDescription("Builds the debug native node-" + ffiNameLower + " N-API addon.");
                task.dependsOn(installNodeFfiHeaders);
                task.getToolClass().set(NodeFfiBuilder.class.getName());
                task.getArguments().addAll(
                    "--project-dir", rootProject.getProjectDir().getAbsolutePath(),
                    "--addon-dir", addonDirectory.getAbsolutePath(),
                    "--build-dir", project.getLayout().getBuildDirectory().get().getAsFile().getAbsolutePath(),
                    "--prebuilt-dir", prebuiltDirectory.getAbsolutePath() + "/debug",
                    "--node-version", nodeVersion,
                    "--configuration", "Debug"
                );
                task.getArguments().addAll(nodeExecutable.map(it -> List.of("--node", it)));
                if (project.getGradle().getStartParameter().isOffline()) {
                    task.getArguments().add("--offline");
                }
            }
        );

        TaskProvider<BuildToolTask> buildNodeFfiRelease = project.getTasks().register(
            "buildNode" + ffiName + "Release",
            BuildToolTask.class,
            task -> {
                task.setGroup("build");
                task.setDescription("Builds the release native node-" + ffiNameLower + " N-API addon.");
                task.dependsOn(installNodeFfiHeaders);
                task.getToolClass().set(NodeFfiBuilder.class.getName());
                task.getArguments().addAll(
                    "--project-dir", rootProject.getProjectDir().getAbsolutePath(),
                    "--addon-dir", addonDirectory.getAbsolutePath(),
                    "--build-dir", project.getLayout().getBuildDirectory().get().getAsFile().getAbsolutePath(),
                    "--prebuilt-dir", prebuiltDirectory.getAbsolutePath(),
                    "--node-version", nodeVersion,
                    "--configuration", "Release"
                );
                task.getArguments().addAll(nodeExecutable.map(it -> List.of("--node", it)));
                if (project.getGradle().getStartParameter().isOffline()) {
                    task.getArguments().add("--offline");
                }
            }
        );

        List<String> crossSlugs = crossHostSlugs(project);
        List<TaskProvider<ExecTask>> buildCrossNodeFfi = new ArrayList<>();
        for (String slug : crossSlugs) {
            for (String configuration : List.of("Debug", "Release")) {
                buildCrossNodeFfi.add(project.getTasks().register(
                    "buildNode" + ffiName + configuration + "For" + nativeTargetSuffix(slug), ExecTask.class, task -> {
                        task.setGroup("build");
                        task.setDescription("Builds the " + configuration + " node-" + ffiNameLower + " N-API addon for " + slug + " by its toolchain.");
                        task.dependsOn(installNodeFfiHeaders);
                        task.doLast(t -> {
                            String payload = slug + ("Debug".equals(configuration) ? "/debug" : "");
                            File buildDir = project.getLayout().getBuildDirectory().get().getAsFile();
                            List<String> arguments = new ArrayList<>(List.of(
                                "--project-dir", rootProject.getProjectDir().getAbsolutePath(),
                                "--addon-dir", addonDirectory.getAbsolutePath(),
                                "--build-dir", buildDir.getAbsolutePath(),
                                "--output-dir", new File(buildDir, "node-cross/" + payload).getAbsolutePath(),
                                "--prebuilt-dir", new File(buildDir, "napi-distribution/" + payload).getAbsolutePath(),
                                "--node", nodeExecutable.get(), "--node-version", nodeVersion,
                                "--platform", slug, "--configuration", configuration
                            ));
                            List<String> clang = crossCompiler(project, slug, "clang", task.getExecOperations());
                            arguments.addAll(List.of("--cc", clang.get(0), "--cxx", clang.get(0) + "++"));
                            clang.stream().skip(1).forEach(argument -> arguments.addAll(List.of("--compiler-argument", argument)));
                            if (project.getGradle().getStartParameter().isOffline()) {
                                arguments.add("--offline");
                            }
                            BuildToolTask.invoke(NodeFfiBuilder.class.getName(), arguments.toArray(String[]::new));
                        });
                    }
                ));
            }
        }

        TaskProvider<DefaultTask> buildNodeFfi = project.getTasks().register(
            "buildNode" + ffiName,
            DefaultTask.class,
            task -> {
                task.setGroup("build");
                task.setDescription("Builds the debug and release native node-" + ffiNameLower + " N-API addons.");
                task.dependsOn(buildNodeFfiDebug, buildNodeFfiRelease);
            }
        );

        project.getTasks().register("stageHostNapiPayload", Sync.class, task -> {
            task.setGroup("build");
            task.setDescription("Stages the debug and release N-API .node binaries this machine builds into build/generated/ffi-payloads/napi");
            task.dependsOn(buildCrossNodeFfi);
            task.from(project.getLayout().getBuildDirectory().dir("node-cross"), spec -> crossSlugs.forEach(slug -> spec.include(slug + "/**")));
            if (currentHostRequired) {
                task.dependsOn(buildNodeFfi);
                task.from(new File(addonDirectory, "build/Release"), spec -> {
                    spec.include("*.node");
                    spec.into(hostSlug);
                });
                task.from(new File(addonDirectory, "build/Debug"), spec -> {
                    spec.include("*.node");
                    spec.into(hostSlug + "/debug");
                });
            }
            task.into(project.getLayout().getBuildDirectory().dir("generated/ffi-payloads/napi"));
        });

        String napiResourceRoot = "node-" + ffiNameLower;
        TaskProvider<Sync> packageFfiNapi = project.getTasks().register("package" + ffiName + "Napi", Sync.class, task -> {
            task.setGroup("build");
            task.setDescription("Packages multi-platform debug and release N-API prebuilds into JS/Wasm resources");
            task.from(addonDirectory, spec -> {
                spec.include("package.json", "index.js");
                spec.into(napiResourceRoot);
            });
            task.dependsOn(buildCrossNodeFfi);
            task.from(project.getLayout().getBuildDirectory().dir("node-cross"), spec -> {
                crossSlugs.forEach(slug -> spec.include(slug + "/**"));
                spec.into(napiResourceRoot + "/prebuilds");
            });
            if (currentHostRequired) {
                task.dependsOn(buildNodeFfi);
                task.from(new File(addonDirectory, "build/Release"), spec -> {
                    spec.include("*.node");
                    spec.into(napiResourceRoot + "/prebuilds/" + hostSlug);
                });
                task.from(new File(addonDirectory, "build/Debug"), spec -> {
                    spec.include("*.node");
                    spec.into(napiResourceRoot + "/prebuilds/" + hostSlug + "/debug");
                });
                task.from(project.getLayout().getBuildDirectory().dir("napi-distribution"), spec -> {
                    spec.exclude(hostSlug + "/**");
                    crossSlugs.forEach(slug -> spec.exclude(slug + "/**"));
                    spec.into(napiResourceRoot + "/prebuilds");
                });
            } else {
                task.from(project.getLayout().getBuildDirectory().dir("napi-distribution"), spec -> {
                    crossSlugs.forEach(slug -> spec.exclude(slug + "/**"));
                    spec.into(napiResourceRoot + "/prebuilds");
                });
            }
            task.into(project.getLayout().getBuildDirectory().dir("generated/napiResources"));
            task.doLast(packaged -> writeNodeBinariesAsJavaScript(((Sync) packaged).getDestinationDir()));
        });

        project.getTasks().register("verifyNapiDistribution", task -> {
            task.setGroup("verification");
            task.setDescription("Verifies debug and release N-API .node prebuilds exist for every required host platform");
            task.dependsOn(packageFfiNapi);
            task.doLast(t -> {
                File prebuildsRoot = project.getLayout().getBuildDirectory()
                    .dir("generated/napiResources/" + napiResourceRoot + "/prebuilds").get().getAsFile();
                for (String slug : resolveRequiredHostSlugs(project)) {
                    verifyNonEmptyNodeBinaryDir(new File(prebuildsRoot, slug), "release N-API payload for " + slug);
                    verifyNonEmptyNodeBinaryDir(new File(prebuildsRoot, slug + "/debug"), "debug N-API payload for " + slug);
                }
            });
        });

        if (hasJsTarget(project)) {
            TaskProvider<Copy> copyNodeFfi = project.getTasks().register(
                "copyNode" + ffiName,
                Copy.class,
                task -> {
                    if (currentHostRequired) {
                        task.dependsOn(buildNodeFfi);
                    }
                    task.dependsOn(
                        rootProject.getTasks().named("kotlinNpmInstall"),
                        rootProject.getTasks().named("kotlinUpgradeYarnLock")
                    );
                    task.getOutputs().upToDateWhen(t -> false);
                    task.from(addonDirectory);
                    task.into(rootProject.getLayout().getBuildDirectory().dir("js/node_modules/" + ffiNpmPackage));
                }
            );
            configureNodeTestCopy(project, copyNodeFfi, List.of("jsNode"));
        }

        if (hasWasmTarget(project)) {
            TaskProvider<Copy> copyWasmNodeFfi = project.getTasks().register(
                "copyWasmNode" + ffiName,
                Copy.class,
                task -> {
                    if (currentHostRequired) {
                        task.dependsOn(buildNodeFfi);
                    }
                    task.dependsOn(
                        rootProject.getTasks().named("kotlinWasmNpmInstall"),
                        rootProject.getTasks().named("kotlinWasmUpgradeYarnLock")
                    );
                    task.getOutputs().upToDateWhen(t -> false);
                    task.from(addonDirectory);
                    task.into(rootProject.getLayout().getBuildDirectory().dir("wasm/node_modules/" + ffiNpmPackage));
                }
            );
            configureNodeTestCopy(project, copyWasmNodeFfi, List.of("wasmJsNode", "wasmWasiNode"));
        }

        return packageFfiNapi;
    }

    /**
     * Writes each add-on {@code x.node} of {@code directory} as the module {@code x.node.js} too. The Kotlin plugin gives
     * the users of a library only its JavaScript files, and Node takes that name where there is no {@code x.node}.
     */
    private static void writeNodeBinariesAsJavaScript(File directory) {
        try (Stream<Path> files = Files.walk(directory.toPath())) {
            for (Path addon : files.filter(file -> file.toString().endsWith(".node")).toList()) {
                String name = addon.getFileName().toString();
                String module = """
                    const fs = require('fs');
                    const os = require('os');
                    const path = require('path');
                    const directory = fs.mkdtempSync(path.join(os.tmpdir(), '%1$s-'));
                    try {
                        const file = path.join(directory, '%1$s');
                        fs.writeFileSync(file, Buffer.from('%2$s', 'base64'), { mode: 0o700 });
                        process.dlopen(module, file);
                    } finally {
                        try {
                            fs.rmSync(directory, { recursive: true, force: true });
                        } catch (_) {
                            // Windows keeps the file of a library that is in use.
                        }
                    }
                    """.formatted(name, Base64.getEncoder().encodeToString(Files.readAllBytes(addon)));
                Files.writeString(addon.resolveSibling(name + ".js"), module);
            }
        } catch (IOException e) {
            throw new GradleException("Failed writing the Node add-ons of " + directory + " as JavaScript", e);
        }
    }

    private static void verifyNonEmptyNodeBinaryDir(File dir, String label) {
        if (!dir.isDirectory()) {
            throw new GradleException("Missing " + label + " directory: " + dir);
        }
        File[] binaries = dir.listFiles((d, name) -> name.endsWith(".node") && new File(d, name).length() > 0L);
        if (binaries == null || binaries.length == 0) {
            throw new GradleException("Missing non-empty .node binary in " + label + " (" + dir + ")");
        }
    }

    private static void configureNodeTestCopy(Project project, TaskProvider<Copy> copyTask, List<String> runnerPrefixes) {
        // KGP names a Node feature test <target>NodeFeature<name>Test.
        project.getTasks().withType(AbstractTestTask.class).matching(task -> {
            String name = task.getName();
            return runnerPrefixes.stream().anyMatch(prefix -> name.startsWith(prefix + "Test")
                || (name.startsWith(prefix + "Feature") && name.endsWith("Test")));
        }).configureEach(task -> task.dependsOn(copyTask));
    }

    private static boolean hasJsTarget(Project project) {
        return project.getTasks().getNames().stream()
            .anyMatch(name -> "compileKotlinJs".equals(name) || name.startsWith("jsNodeTest"));
    }

    private static boolean hasWasmTarget(Project project) {
        return project.getTasks().getNames().stream()
            .anyMatch(name -> name.startsWith("wasmJs") || name.startsWith("wasmWasi"));
    }

    public static void configureIncludedBuildsFfi(Project project, boolean jvmFfiEnabled) {
        Project rootProject = project.getRootProject();
        boolean hasJvmTest = project.getTasks().getNames().contains("jvmTest");
        boolean jsEnabled = hasJsTarget(project);
        boolean wasmEnabled = hasWasmTarget(project);
        List<String> extraJavaLibPaths = new ArrayList<>();
        if (jvmFfiEnabled) {
            extraJavaLibPaths.add(project.getLayout().getBuildDirectory().dir("natives").get().getAsFile().getAbsolutePath());
        }
        for (IncludedBuild ib : project.getGradle().getIncludedBuilds()) {
            File ibPropsFile = new File(ib.getProjectDir(), "gradle.properties");
            if (!ibPropsFile.exists()) {
                continue;
            }
            Map<String, String> ibProps = new HashMap<>();
            try {
                for (String rawLine : Files.readAllLines(ibPropsFile.toPath(), StandardCharsets.UTF_8)) {
                    String line = rawLine.trim();
                    int eq = line.indexOf('=');
                    if (!line.isEmpty() && !line.startsWith("#") && eq > 0) {
                        ibProps.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
                    }
                }
            } catch (IOException ignored) {
                continue;
            }
            String ibFfiRaw = ibProps.getOrDefault("project.ffi.name", "Ffi").trim();
            String ibFfiName = ibFfiRaw.isEmpty() ? "Ffi" : Character.toUpperCase(ibFfiRaw.charAt(0)) + ibFfiRaw.substring(1);
            String ibFfiLower = ibFfiRaw.toLowerCase(Locale.ROOT);
            boolean ibJvmFfi = "true".equalsIgnoreCase(ibProps.getOrDefault("project.ffi.jvm", "false").trim());
            boolean ibNapiFfi = "true".equalsIgnoreCase(ibProps.getOrDefault("project.ffi.napi", "false").trim());
            boolean ibHasLibrarySubproject = new File(ib.getProjectDir(), "library").isDirectory();
            String ibTaskPrefix = ibHasLibrarySubproject ? ":library" : "";
            String ibBuildPrefix = ibHasLibrarySubproject ? "library/build" : "build";

            if (ibJvmFfi && hasJvmTest) {
                extraJavaLibPaths.add(new File(ib.getProjectDir(), ibBuildPrefix + "/natives").getAbsolutePath());
                project.getTasks().named("jvmTest", Test.class, t -> t.dependsOn(ib.task(ibTaskPrefix + ":compile" + ibFfiName + "Jni")));
            }
            if (ibNapiFfi) {
                if (jsEnabled) {
                    TaskProvider<Copy> copyIbNode = project.getTasks().register(
                        "copyIncludedNode" + ibFfiName,
                        Copy.class,
                        task -> {
                            task.dependsOn(
                                ib.task(ibTaskPrefix + ":buildNode" + ibFfiName),
                                rootProject.getTasks().named("kotlinNpmInstall"),
                                rootProject.getTasks().named("kotlinUpgradeYarnLock")
                            );
                            task.getOutputs().upToDateWhen(t -> false);
                            task.from(new File(ib.getProjectDir(), "src/js/node-" + ibFfiLower + "/dist"));
                            task.into(rootProject.getLayout().getBuildDirectory().dir("js/node_modules/@kotlinmania/" + ibFfiLower + "-native-bindings"));
                        }
                    );
                    configureNodeTestCopy(project, copyIbNode, List.of("jsNode"));
                }
                if (wasmEnabled) {
                    TaskProvider<Copy> copyIbWasmNode = project.getTasks().register(
                        "copyIncludedWasmNode" + ibFfiName,
                        Copy.class,
                        task -> {
                            task.dependsOn(
                                ib.task(ibTaskPrefix + ":buildNode" + ibFfiName),
                                rootProject.getTasks().named("kotlinWasmNpmInstall"),
                                rootProject.getTasks().named("kotlinWasmUpgradeYarnLock")
                            );
                            task.getOutputs().upToDateWhen(t -> false);
                            task.from(new File(ib.getProjectDir(), "src/js/node-" + ibFfiLower + "/dist"));
                            task.into(rootProject.getLayout().getBuildDirectory().dir("wasm/node_modules/@kotlinmania/" + ibFfiLower + "-native-bindings"));
                        }
                    );
                    configureNodeTestCopy(project, copyIbWasmNode, List.of("wasmJsNode", "wasmWasiNode"));
                }
            }
        }
        if (!extraJavaLibPaths.isEmpty() && hasJvmTest) {
            String joined = String.join(File.pathSeparator, extraJavaLibPaths);
            project.getTasks().named("jvmTest", Test.class, t -> t.systemProperty("java.library.path", joined));
        }
    }

    private static File ensureKonanDependency(
        Project project,
        String name,
        File konanDataDir,
        File konanDeps,
        ExecOperations execOps
    ) {
        File compilerDeps = new File(konanDataDir, "dependencies");
        File compilerDir = new File(compilerDeps, name);
        File compilerReceipt = new File(compilerDeps, ".extracted");
        if (isReceiptExtracted(compilerReceipt, name, compilerDir)) {
            return compilerDir;
        }
        File targetDir = new File(konanDeps, name);
        String[] list = targetDir.list();
        if (targetDir.isDirectory() && list != null && list.length > 0) {
            return targetDir;
        }
        konanDeps.mkdirs();
        File cacheDir = new File(konanDeps, "cache");
        cacheDir.mkdirs();
        File archive = new File(cacheDir, name + ".tar.gz");
        String url = "https://download.jetbrains.com/kotlin/native/"
            + (name.startsWith("llvm-") ? "resources/llvm/" + name.replaceFirst("^llvm-(.*)-essentials-.*$", "$1") + "/" : "") + name + ".tar.gz";
        if (!archive.exists() || archive.length() == 0L) {
            if (project.getGradle().getStartParameter().isOffline()) {
                throw new GradleException("Missing Kotlin/Native dependency " + name + " in " + konanDeps + "; offline mode forbids downloading " + url);
            }
            System.out.println("Downloading Kotlin/Native dependency " + name + " from " + url + " ...");
            execOps.exec(s -> s.commandLine("curl", "-sSL", url, "-o", archive.getAbsolutePath())).assertNormalExitValue();
        }
        System.out.println("Extracting " + archive + " into " + konanDeps + " ...");
        execOps.exec(s -> s.commandLine("tar", "-xzf", archive.getAbsolutePath(), "-C", konanDeps.getAbsolutePath())).assertNormalExitValue();
        String[] extracted = targetDir.list();
        if (!targetDir.isDirectory() || extracted == null || extracted.length == 0) {
            throw new GradleException("Native wrapper dependency extraction produced no directory: " + targetDir);
        }
        return targetDir;
    }

    private static boolean isReceiptExtracted(File receipt, String name, File dir) {
        if (!receipt.isFile() || !dir.isDirectory()) {
            return false;
        }
        String[] list = dir.list();
        if (list == null || list.length == 0) {
            return false;
        }
        try {
            return Files.readAllLines(receipt.toPath(), StandardCharsets.UTF_8).contains(name);
        } catch (IOException e) {
            return false;
        }
    }

    private static void copyPrebuilt(Project project, String konanTargetName, String ffiWrapperBase, File outFile) {
        File prebuilt = project.file("src/native/interop/cinterop/targets/" + konanTargetName + "/" + ffiWrapperBase + ".a");
        File fallback = project.file("src/native/interop/cinterop/" + ffiWrapperBase + ".a");
        try {
            if (prebuilt.exists()) {
                Files.copy(prebuilt.toPath(), outFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } else if (fallback.exists()) {
                Files.copy(fallback.toPath(), outFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new GradleException("Failed to copy prebuilt wrapper archive to " + outFile, e);
        }
    }

    private static boolean matchesTargetAssembly(String fileName, boolean isArm64, boolean isX64) {
        if (!fileName.endsWith(".S") && !fileName.endsWith(".s")) {
            return false;
        }
        String stem = fileName.substring(0, fileName.length() - 2).toLowerCase(Locale.ROOT);
        if (stem.endsWith("_aarch64") || stem.endsWith("_arm64")) {
            return isArm64;
        }
        if (stem.endsWith("_x86_64") || stem.endsWith("_amd64") || stem.endsWith("_x64")) {
            return isX64;
        }
        return true;
    }

    private static List<File> collectMatchingAsmSources(File dir, boolean isArm64, boolean isX64) {
        if (!dir.isDirectory()) {
            return List.of();
        }
        File[] files = dir.listFiles((d, name) -> matchesTargetAssembly(name, isArm64, isX64));
        if (files == null || files.length == 0) {
            return List.of();
        }
        List<File> result = new ArrayList<>(List.of(files));
        result.sort((a, b) -> a.getName().compareTo(b.getName()));
        return result;
    }

    /// The objects a crate ships already assembled for one target: every `*.o` and `*.obj` at the top of
    /// `targets/<konanTarget>/` under the cinterop folder, in name order. They are linked as they are,
    /// in place of assembling: nothing here builds them.
    ///
    /// @param cinteropDir the port's `src/native/interop/cinterop` folder
    /// @param konanTargetName the Kotlin/Native name of the target being built, or null for a host it has no name for
    private static List<File> collectPrebuiltObjects(File cinteropDir, String konanTargetName) {
        if (konanTargetName == null) {
            return List.of();
        }
        File[] files = new File(cinteropDir, "targets/" + konanTargetName)
            .listFiles((d, name) -> name.endsWith(".o") || name.endsWith(".obj"));
        if (files == null || files.length == 0) {
            return List.of();
        }
        List<File> result = new ArrayList<>(List.of(files));
        result.sort((a, b) -> a.getName().compareTo(b.getName()));
        return result;
    }

    /// The Kotlin/Native name of the host a JNI library is built for, which names its prebuilt objects' folder.
    private static String hostKonanTargetName(boolean isWindowsHost, boolean isMacHost, boolean hostIsArm64, boolean hostIsX64) {
        if (isWindowsHost) {
            return hostIsX64 ? "mingw_x64" : null;
        }
        if (isMacHost) {
            return hostIsArm64 ? "macos_arm64" : hostIsX64 ? "macos_x64" : null;
        }
        return hostIsArm64 ? "linux_arm64" : hostIsX64 ? "linux_x64" : null;
    }

    private static boolean compileSingleNativeObject(
        Project project,
        String konanTargetName,
        File konanDataDir,
        File konanDeps,
        boolean isDebug,
        boolean isMac,
        boolean isLinux,
        boolean isWindows,
        ExecOperations execOps,
        File srcFile,
        File tempObj
    ) {
        String srcName = srcFile.getName();
        boolean isCpp = srcName.endsWith(".cpp") || srcName.endsWith(".cxx") || srcName.endsWith(".cc");
        boolean isAsm = srcName.endsWith(".S") || srcName.endsWith(".s");
        String optFlag = isDebug ? "-O0" : "-O2";
        String defFlag = isDebug ? "-g" : "-DNDEBUG";

        if (isMac && (konanTargetName.startsWith("macos") || konanTargetName.startsWith("ios")
            || konanTargetName.startsWith("tvos") || konanTargetName.startsWith("watchos"))) {
            String appleTriple;
            String sdkName;
            switch (konanTargetName) {
                case "macos_arm64" -> { appleTriple = "arm64-apple-macos14.0"; sdkName = "macosx"; }
                case "ios_arm64" -> { appleTriple = "arm64-apple-ios14.0"; sdkName = "iphoneos"; }
                case "ios_simulator_arm64" -> { appleTriple = "arm64-apple-ios14.0-simulator"; sdkName = "iphonesimulator"; }
                case "watchos_device_arm64" -> { appleTriple = "arm64-apple-watchos7.0"; sdkName = "watchos"; }
                case "watchos_simulator_arm64" -> { appleTriple = "arm64-apple-watchos7.0-simulator"; sdkName = "watchsimulator"; }
                case "tvos_arm64" -> { appleTriple = "arm64-apple-tvos14.0"; sdkName = "appletvos"; }
                case "tvos_simulator_arm64" -> { appleTriple = "arm64-apple-tvos14.0-simulator"; sdkName = "appletvsimulator"; }
                default -> { appleTriple = "arm64-apple-macos14.0"; sdkName = "macosx"; }
            }
            List<String> cmd = new ArrayList<>(List.of(
                "xcrun", "-sdk", sdkName, isCpp ? "clang++" : "clang", "-target", appleTriple
            ));
            if (isAsm) {
                if (isDebug) cmd.add("-g");
            } else {
                cmd.addAll(List.of(optFlag, defFlag, "-fvisibility=hidden", "-Wall", "-Wextra", "-Werror", "-Wno-unused-parameter"));
            }
            cmd.addAll(List.of("-c", "-I" + srcFile.getParent(), srcFile.getAbsolutePath(), "-o", tempObj.getAbsolutePath()));
            execOps.exec(s -> s.commandLine(cmd)).assertNormalExitValue();
            return true;
        } else if (konanTargetName.startsWith("android")) {
            String hostToolchain = isMac ? "osx" : "linux";
            File ndkDir = ensureKonanDependency(
                project, "target-toolchain-2-" + hostToolchain + "-android_ndk", konanDataDir, konanDeps, execOps
            );
            ensureKonanDependency(project, "target-sysroot-1-android_ndk", konanDataDir, konanDeps, execOps);
            File sysroot = new File(ndkDir, "sysroot");
            String clangSuffix = isCpp ? "clang++" : "clang";
            boolean isArm64 = konanTargetName.contains("arm64");
            String clangTarget = isArm64 ? "aarch64-linux-android" : "x86_64-linux-android";
            File clangBin = new File(ndkDir, "bin/" + clangTarget + KOTLIN_NATIVE_ANDROID_API + "-" + clangSuffix);
            if (clangBin.exists() && sysroot.exists()) {
                List<String> cmd = new ArrayList<>(List.of(
                    clangBin.getAbsolutePath(), "--sysroot=" + sysroot.getAbsolutePath(), "-fPIC"
                ));
                if (isArm64) {
                    cmd.add("-mbranch-protection=standard");
                }
                if (isAsm) {
                    if (isDebug) cmd.add("-g");
                } else {
                    cmd.addAll(List.of(optFlag, defFlag, "-fvisibility=hidden", "-Wall", "-Wextra", "-Werror", "-Wno-unused-parameter"));
                }
                cmd.addAll(List.of("-c", "-I" + srcFile.getParent(), srcFile.getAbsolutePath(), "-o", tempObj.getAbsolutePath()));
                execOps.exec(s -> s.commandLine(cmd)).assertNormalExitValue();
                return true;
            }
            return false;
        } else if (konanTargetName.startsWith("linux")) {
            String targetTriple = konanTargetName.contains("arm64")
                ? "aarch64-unknown-linux-gnu" : "x86_64-unknown-linux-gnu";
            String gccDirName = konanTargetName.contains("arm64")
                ? "aarch64-unknown-linux-gnu-gcc-8.3.0-glibc-2.25-kernel-4.9-2"
                : "x86_64-unknown-linux-gnu-gcc-8.3.0-glibc-2.19-kernel-4.9-2";
            if (isLinux) {
                File gccDirectory = ensureKonanDependency(project, gccDirName, konanDataDir, konanDeps, execOps);
                File sysroot = new File(gccDirectory, targetTriple + "/sysroot");
                if (!sysroot.isDirectory()) {
                    throw new GradleException("Missing target sysroot for " + konanTargetName + ": " + sysroot);
                }
                List<String> cmd = new ArrayList<>(List.of(
                    isCpp ? "clang++" : "clang", "--target=" + targetTriple, "--sysroot=" + sysroot.getAbsolutePath(), "-fPIC"
                ));
                if (isAsm) {
                    if (isDebug) cmd.add("-g");
                } else {
                    cmd.addAll(List.of(optFlag, defFlag, "-fvisibility=hidden", "-Wall", "-Wextra", "-Werror", "-Wno-unused-parameter"));
                }
                cmd.addAll(List.of("-c", "-I" + srcFile.getParent(), srcFile.getAbsolutePath(), "-o", tempObj.getAbsolutePath()));
                execOps.exec(s -> s.commandLine(cmd)).assertNormalExitValue();
                return true;
            } else if (isMac) {
                File gccDirectory = ensureKonanDependency(project, gccDirName, konanDataDir, konanDeps, execOps);
                File ndkDirectory = ensureKonanDependency(
                    project, "target-toolchain-2-osx-android_ndk", konanDataDir, konanDeps, execOps
                );
                File sysroot = new File(gccDirectory, targetTriple + "/sysroot");
                File llvmAr = new File(ndkDirectory, "bin/llvm-ar");
                if (sysroot.exists() && llvmAr.exists()) {
                    List<String> cmd = new ArrayList<>(List.of(
                        isCpp ? "clang++" : "clang", "--target=" + targetTriple, "--sysroot=" + sysroot.getAbsolutePath(), "-fPIC"
                    ));
                    if (isAsm) {
                        if (isDebug) cmd.add("-g");
                    } else {
                        cmd.addAll(List.of(optFlag, defFlag, "-fvisibility=hidden", "-Wall", "-Wextra", "-Werror", "-Wno-unused-parameter"));
                    }
                    cmd.addAll(List.of("-c", "-I" + srcFile.getParent(), srcFile.getAbsolutePath(), "-o", tempObj.getAbsolutePath()));
                    execOps.exec(s -> s.commandLine(cmd)).assertNormalExitValue();
                    return true;
                }
            }
            return false;
        } else if (konanTargetName.startsWith("mingw")) {
            File mingwSysroot = ensureKonanDependency(project, "msys2-mingw-w64-x86_64-2", konanDataDir, konanDeps, execOps);
            if ((isWindows && mingwSysroot.exists()) || isMac) {
                if (isMac) {
                    File ndkDirectory = ensureKonanDependency(
                        project, "target-toolchain-2-osx-android_ndk", konanDataDir, konanDeps, execOps
                    );
                    File llvmAr = new File(ndkDirectory, "bin/llvm-ar");
                    if (!mingwSysroot.exists() || !llvmAr.exists()) {
                        return false;
                    }
                }
                List<String> cmd = new ArrayList<>(List.of(
                    isCpp ? "clang++" : "clang", "--target=x86_64-w64-mingw32", "--sysroot=" + mingwSysroot.getAbsolutePath()
                ));
                if (isAsm) {
                    if (isDebug) cmd.add("-g");
                } else {
                    cmd.addAll(List.of(optFlag, defFlag, "-Wall", "-Wextra", "-Werror", "-Wno-unused-parameter"));
                }
                cmd.addAll(List.of("-c", "-I" + srcFile.getParent(), srcFile.getAbsolutePath(), "-o", tempObj.getAbsolutePath()));
                execOps.exec(s -> s.commandLine(cmd)).assertNormalExitValue();
                return true;
            }
            return false;
        }
        return false;
    }

    private static void archiveNativeObjects(
        Project project,
        String konanTargetName,
        File konanDataDir,
        File konanDeps,
        boolean isMac,
        boolean isLinux,
        boolean isWindows,
        ExecOperations execOps,
        File archiveFile,
        List<File> objFiles
    ) {
        List<String> cmd = new ArrayList<>();
        if (isMac && (konanTargetName.startsWith("macos") || konanTargetName.startsWith("ios")
            || konanTargetName.startsWith("tvos") || konanTargetName.startsWith("watchos"))) {
            String sdkName = switch (konanTargetName) {
                case "ios_arm64" -> "iphoneos";
                case "ios_simulator_arm64" -> "iphonesimulator";
                case "watchos_device_arm64" -> "watchos";
                case "watchos_simulator_arm64" -> "watchsimulator";
                case "tvos_arm64" -> "appletvos";
                case "tvos_simulator_arm64" -> "appletvsimulator";
                default -> "macosx";
            };
            cmd.addAll(List.of("xcrun", "-sdk", sdkName, "ar", "rcs", archiveFile.getAbsolutePath()));
        } else if (konanTargetName.startsWith("android")) {
            String hostToolchain = isMac ? "osx" : "linux";
            File ndkDir = ensureKonanDependency(
                project, "target-toolchain-2-" + hostToolchain + "-android_ndk", konanDataDir, konanDeps, execOps
            );
            boolean isArm64 = konanTargetName.contains("arm64");
            File arBin = isArm64
                ? new File(ndkDir, "bin/aarch64-linux-android-ar")
                : new File(ndkDir, "bin/x86_64-linux-android-ar");
            if (!arBin.exists()) {
                arBin = new File(ndkDir, "bin/llvm-ar");
            }
            cmd.addAll(List.of(arBin.getAbsolutePath(), "rcs", archiveFile.getAbsolutePath()));
        } else if (konanTargetName.startsWith("linux")) {
            if (isLinux) {
                cmd.addAll(List.of("ar", "rcs", archiveFile.getAbsolutePath()));
            } else {
                File ndkDirectory = ensureKonanDependency(
                    project, "target-toolchain-2-osx-android_ndk", konanDataDir, konanDeps, execOps
                );
                cmd.addAll(List.of(new File(ndkDirectory, "bin/llvm-ar").getAbsolutePath(), "rcs", archiveFile.getAbsolutePath()));
            }
        } else if (konanTargetName.startsWith("mingw")) {
            if (isWindows) {
                File mingwSysroot = ensureKonanDependency(project, "msys2-mingw-w64-x86_64-2", konanDataDir, konanDeps, execOps);
                File arExe = new File(mingwSysroot, "bin/ar.exe");
                cmd.addAll(List.of(arExe.exists() ? arExe.getAbsolutePath() : "ar", "rcs", archiveFile.getAbsolutePath()));
            } else {
                File ndkDirectory = ensureKonanDependency(
                    project, "target-toolchain-2-osx-android_ndk", konanDataDir, konanDeps, execOps
                );
                cmd.addAll(List.of(new File(ndkDirectory, "bin/llvm-ar").getAbsolutePath(), "rcs", archiveFile.getAbsolutePath()));
            }
        } else {
            throw new GradleException("Unsupported native target for archive creation: " + konanTargetName);
        }
        for (File obj : objFiles) {
            cmd.add(obj.getAbsolutePath());
        }
        execOps.exec(s -> s.commandLine(cmd)).assertNormalExitValue();
    }

    public static TaskProvider<WasmWasiCCompileTask> registerWasmWasiFfiTasks(
        Project project,
        String ffiName,
        String ffiNameLower,
        File konanDataDir
    ) {
        String taskName = "compile" + ffiName + "WasmWasiC";
        return project.getTasks().register(taskName, WasmWasiCCompileTask.class, task -> {
            task.setGroup("build");
            task.setDescription("Compiles portable C/wrapper sources to wasm32 and links " + ffiNameLower + "_c.wasm for wasmWasi.");
            File cinteropDir = project.file("src/native/interop/cinterop");
            File outDir = project.getLayout().getBuildDirectory().dir("wasm-ffi").get().getAsFile();
            task.getOutputDirectory().set(outDir);
            task.getInputs().files(project.fileTree(cinteropDir, spec -> spec.include("**/*.c", "**/*.h")));
            task.doLast(t -> {
                outDir.mkdirs();
                File outWasm = new File(outDir, ffiNameLower + "_c.wasm");
                List<File> portableSources = collectPortableWasmCFiles(cinteropDir);
                if (portableSources.isEmpty()) {
                    if (outWasm.exists()) {
                        outWasm.delete();
                    }
                    return;
                }
                ExecOperations execOps = task.getExecOperations();
                File konanDeps = project.getLayout().getBuildDirectory().dir("native-wrapper-dependencies").get().getAsFile();
                String llvmBin = VerificationSupport.resolveKonanLlvmBin(konanDataDir);
                if (llvmBin.isEmpty()) {
                    String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
                    String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
                    if (os.contains("mac") && ("aarch64".equals(arch) || "arm64".equals(arch))) {
                        File llvm = ensureKonanDependency(project, "llvm-21-aarch64-macos-essentials-97", konanDataDir, konanDeps, execOps);
                        llvmBin = new File(llvm, "bin").getAbsolutePath();
                    }
                }
                String isWin = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows") ? ".exe" : "";
                String clangExe = llvmBin.isEmpty() ? "clang" + isWin : findExecutable(new File(llvmBin), List.of("clang-21" + isWin, "clang" + isWin));
                String lldExe = llvmBin.isEmpty() ? "lld" + isWin : findExecutable(new File(llvmBin), List.of("lld" + isWin, "wasm-ld" + isWin));
                if (clangExe == null || lldExe == null) {
                    throw new GradleException("Unable to locate clang/lld for Wasm32 C compilation in " + llvmBin);
                }

                File shimIncludeDir = new File(outDir, "shim-include");
                File objDir = new File(outDir, "objs");
                shimIncludeDir.mkdirs();
                objDir.mkdirs();
                File libcShimSrc = writeWasmFreestandingShims(shimIncludeDir, outDir);

                List<File> allSources = new ArrayList<>();
                allSources.add(libcShimSrc);
                allSources.addAll(portableSources);
                List<File> objs = new ArrayList<>();
                for (int i = 0; i < allSources.size(); i++) {
                    File src = allSources.get(i);
                    File obj = new File(objDir, String.format(Locale.ROOT, "%03d_%s.o", i, src.getName()));
                    execOps.exec(s -> s.commandLine(
                        clangExe,
                        "--target=wasm32-unknown-unknown",
                        "-ffreestanding",
                        "-O2",
                        "-DNDEBUG",
                        "-D__LP64__",
                        "-I" + shimIncludeDir.getAbsolutePath(),
                        "-I" + cinteropDir.getAbsolutePath(),
                        "-Wno-unused-parameter",
                        "-c",
                        src.getAbsolutePath(),
                        "-o",
                        obj.getAbsolutePath()
                    )).assertNormalExitValue();
                    objs.add(obj);
                }

                List<String> linkCmd = new ArrayList<>(List.of(
                    lldExe,
                    "-flavor",
                    "wasm",
                    "--no-entry",
                    "--import-memory",
                    "--allow-undefined",
                    "--export-all",
                    "--global-base=1048576",
                    "-z",
                    "stack-size=1048576",
                    "--initial-memory=4194304",
                    "-o",
                    outWasm.getAbsolutePath()
                ));
                for (File obj : objs) {
                    linkCmd.add(obj.getAbsolutePath());
                }
                execOps.exec(s -> s.commandLine(linkCmd)).assertNormalExitValue();
            });
        });
    }

    public static void mergeWasmWasiFfiModule(
        File driverDir,
        File cWasmFile,
        String ffiNameLower,
        File gradleUserHomeDir
    ) {
        if (!cWasmFile.isFile() || cWasmFile.length() == 0L || !driverDir.isDirectory()) {
            return;
        }
        File[] wasmFiles = driverDir.listFiles((dir, name) ->
            name.endsWith(".wasm")
                && !name.endsWith(".patched.wasm")
                && !name.endsWith(".merged.wasm")
                && !name.endsWith("_c.wasm")
        );
        if (wasmFiles == null || wasmFiles.length == 0) {
            return;
        }
        for (File targetWasm : wasmFiles) {
            try {
                byte[] bytes = Files.readAllBytes(targetWasm.toPath());
                if (!wasmImportsModule(bytes, ffiNameLower)) {
                    continue;
                }
                File wasmMerge = findBinaryenTool(gradleUserHomeDir, "wasm-merge");
                if (wasmMerge == null) {
                    throw new GradleException("Could not find Binaryen wasm-merge under " + new File(gradleUserHomeDir, "binaryen") + " or PATH");
                }
                File patchedWasm = new File(driverDir, targetWasm.getName() + ".patched.wasm");
                File mergedWasm = new File(driverDir, targetWasm.getName() + ".merged.wasm");
                Files.write(patchedWasm.toPath(), patchWasmMemoryMinPages(bytes, 64));

                ProcessBuilder pb = new ProcessBuilder(
                    wasmMerge.getAbsolutePath(),
                    patchedWasm.getAbsolutePath(),
                    "env",
                    cWasmFile.getAbsolutePath(),
                    ffiNameLower,
                    "--enable-gc",
                    "--enable-exception-handling",
                    "--enable-reference-types",
                    "--enable-multivalue",
                    "--enable-bulk-memory",
                    "--enable-sign-ext",
                    "--enable-nontrapping-float-to-int",
                    "--enable-mutable-globals",
                    "--enable-simd",
                    "--enable-tail-call",
                    "-o",
                    mergedWasm.getAbsolutePath()
                );
                pb.inheritIO();
                int exit = pb.start().waitFor();
                if (exit != 0) {
                    throw new GradleException("wasm-merge failed with exit code " + exit + " for " + targetWasm);
                }
                Files.move(mergedWasm.toPath(), targetWasm.toPath(), StandardCopyOption.REPLACE_EXISTING);
                Files.deleteIfExists(patchedWasm.toPath());
            } catch (IOException | InterruptedException e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                throw new GradleException("Failed merging wasmWasi FFI C module into " + targetWasm, e);
            }
        }
    }

    private static List<File> collectPortableWasmCFiles(File cinteropDir) {
        if (!cinteropDir.isDirectory()) {
            return List.of();
        }
        File[] topC = cinteropDir.listFiles((d, name) -> name.endsWith(".c"));
        if (topC == null || topC.length == 0) {
            return List.of();
        }
        Set<String> excludedTokens = Set.of(
            "aarch64main", "x86_64main", "linux", "mingw", "android", "ios", "macos", "tvos", "watchos"
        );
        List<File> result = new ArrayList<>();
        for (File file : topC) {
            String name = file.getName();
            if ("ffi_wrapper.c".equals(name)) {
                continue;
            }
            if (name.startsWith("csrc_")) {
                result.add(file);
            } else if (name.endsWith("_wrapper.c")) {
                boolean archOrOsSpecific = excludedTokens.stream().anyMatch(name::contains);
                if (!archOrOsSpecific) {
                    result.add(file);
                }
            }
        }
        result.sort(Comparator.comparing(File::getName));
        return result;
    }

    private static File writeWasmFreestandingShims(File shimIncludeDir, File outDir) {
        try {
            Files.writeString(
                new File(shimIncludeDir, "errno.h").toPath(),
                "#ifndef _KM_WASM_ERRNO_H\n#define _KM_WASM_ERRNO_H\nextern int errno;\n"
                    + "#define EINVAL 22\n#define ERANGE 34\n#define ENOMEM 12\n#endif\n",
                StandardCharsets.UTF_8
            );
            Files.writeString(
                new File(shimIncludeDir, "assert.h").toPath(),
                "#ifndef _KM_WASM_ASSERT_H\n#define _KM_WASM_ASSERT_H\n#ifdef NDEBUG\n"
                    + "#define assert(x) ((void)0)\n#else\n#define assert(x) ((x) ? (void)0 : __builtin_trap())\n#endif\n#endif\n",
                StandardCharsets.UTF_8
            );
            Files.writeString(
                new File(shimIncludeDir, "string.h").toPath(),
                "#ifndef _KM_WASM_STRING_H\n#define _KM_WASM_STRING_H\n#include <stddef.h>\n"
                    + "void *memcpy(void *dst, const void *src, size_t n);\n"
                    + "void *memmove(void *dst, const void *src, size_t n);\n"
                    + "void *memset(void *dst, int c, size_t n);\n"
                    + "int memcmp(const void *a, const void *b, size_t n);\n"
                    + "size_t strlen(const char *s);\n#endif\n",
                StandardCharsets.UTF_8
            );
            Files.writeString(
                new File(shimIncludeDir, "stdlib.h").toPath(),
                "#ifndef _KM_WASM_STDLIB_H\n#define _KM_WASM_STDLIB_H\n#include <stddef.h>\nvoid abort(void);\n#endif\n",
                StandardCharsets.UTF_8
            );
            File shimC = new File(outDir, "wasm_libc_shim.c");
            Files.writeString(
                shimC.toPath(),
                """
                #include <stddef.h>
                int errno = 0;
                void *memcpy(void *dst, const void *src, size_t n) {
                    unsigned char *d = dst;
                    const unsigned char *s = src;
                    for (size_t i = 0; i < n; i++) d[i] = s[i];
                    return dst;
                }
                void *memmove(void *dst, const void *src, size_t n) {
                    unsigned char *d = dst;
                    const unsigned char *s = src;
                    if (d < s) {
                        for (size_t i = 0; i < n; i++) d[i] = s[i];
                    } else if (d > s) {
                        for (size_t i = n; i > 0; i--) d[i - 1] = s[i - 1];
                    }
                    return dst;
                }
                void *memset(void *dst, int c, size_t n) {
                    unsigned char *d = dst;
                    for (size_t i = 0; i < n; i++) d[i] = (unsigned char)c;
                    return dst;
                }
                int memcmp(const void *a, const void *b, size_t n) {
                    const unsigned char *x = a;
                    const unsigned char *y = b;
                    for (size_t i = 0; i < n; i++) {
                        if (x[i] != y[i]) return x[i] < y[i] ? -1 : 1;
                    }
                    return 0;
                }
                size_t strlen(const char *s) {
                    size_t n = 0;
                    while (s[n]) n++;
                    return n;
                }
                void abort(void) {
                    __builtin_trap();
                }
                typedef unsigned long long km_u64;
                typedef unsigned __int128 km_u128;
                km_u128 __multi3(km_u128 a, km_u128 b) {
                    km_u64 a_lo = (km_u64)a;
                    km_u64 a_hi = (km_u64)(a >> 64);
                    km_u64 b_lo = (km_u64)b;
                    km_u64 b_hi = (km_u64)(b >> 64);
                    km_u64 a0 = (unsigned)a_lo;
                    km_u64 a1 = a_lo >> 32;
                    km_u64 b0 = (unsigned)b_lo;
                    km_u64 b1 = b_lo >> 32;
                    km_u64 p00 = a0 * b0;
                    km_u64 p01 = a0 * b1;
                    km_u64 p10 = a1 * b0;
                    km_u64 p11 = a1 * b1;
                    km_u64 mid = (p00 >> 32) + (unsigned)p01 + (unsigned)p10;
                    km_u64 lo = (p00 & 0xffffffffULL) | (mid << 32);
                    km_u64 hi = p11 + (p01 >> 32) + (p10 >> 32) + (mid >> 32) + a_lo * b_hi + a_hi * b_lo;
                    return ((km_u128)hi << 64) | lo;
                }
                """,
                StandardCharsets.UTF_8
            );
            return shimC;
        } catch (IOException e) {
            throw new GradleException("Failed generating wasm freestanding shims", e);
        }
    }

    private static String findExecutable(File binDir, List<String> candidates) {
        for (String name : candidates) {
            File f = new File(binDir, name);
            if (f.canExecute()) {
                return f.getAbsolutePath();
            }
        }
        return null;
    }

    private static File findBinaryenTool(File gradleUserHomeDir, String toolName) {
        boolean isWin = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows");
        String leaf = isWin ? toolName + ".exe" : toolName;
        File binaryenRoot = new File(gradleUserHomeDir, "binaryen");
        if (binaryenRoot.isDirectory()) {
            File[] dirs = binaryenRoot.listFiles((d, name) -> name.startsWith("binaryen-"));
            if (dirs != null) {
                Arrays.sort(dirs, Comparator.comparing(File::getName).reversed());
                for (File dir : dirs) {
                    File cand = new File(dir, "bin/" + leaf);
                    if (cand.canExecute()) {
                        return cand;
                    }
                }
            }
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String p : pathEnv.split(File.pathSeparator)) {
                File cand = new File(p, leaf);
                if (cand.canExecute()) {
                    return cand;
                }
            }
        }
        return null;
    }

    private static boolean wasmImportsModule(byte[] data, String moduleName) {
        if (data.length < 8) {
            return false;
        }
        int pos = 8;
        while (pos < data.length) {
            int secId = data[pos++] & 0xff;
            int[] secLen = readUleb(data, pos);
            pos = secLen[1];
            int secEnd = pos + secLen[0];
            if (secId == 2) {
                int[] count = readUleb(data, pos);
                int p = count[1];
                for (int i = 0; i < count[0] && p < secEnd; i++) {
                    int[] modLen = readUleb(data, p);
                    int modStart = modLen[1];
                    int modEnd = modStart + modLen[0];
                    String mod = new String(data, modStart, modLen[0], StandardCharsets.UTF_8);
                    if (moduleName.equals(mod)) {
                        return true;
                    }
                    int[] fieldLen = readUleb(data, modEnd);
                    p = fieldLen[1] + fieldLen[0];
                    int kind = data[p++] & 0xff;
                    switch (kind) {
                        case 0, 1 -> p = readUleb(data, p)[1];
                        case 2 -> {
                            int limFlags = data[p++] & 0xff;
                            p = readUleb(data, p)[1];
                            if ((limFlags & 0x01) != 0) {
                                p = readUleb(data, p)[1];
                            }
                        }
                        case 3 -> p += 2;
                        case 4 -> {
                            p++;
                            p = readUleb(data, p)[1];
                        }
                        default -> {
                            return false;
                        }
                    }
                }
                return false;
            }
            pos = secEnd;
        }
        return false;
    }

    private static byte[] patchWasmMemoryMinPages(byte[] data, int minPages) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length + 16);
        out.write(data, 0, 8);
        int pos = 8;
        boolean patched = false;
        while (pos < data.length) {
            int secId = data[pos++] & 0xff;
            int[] secLen = readUleb(data, pos);
            pos = secLen[1];
            int bodyLen = secLen[0];
            if (secId == 5 && !patched) {
                int[] count = readUleb(data, pos);
                int p = count[1];
                int flags = data[p++] & 0xff;
                int[] curMin = readUleb(data, p);
                int restStart = curMin[1];
                int restLen = (pos + bodyLen) - restStart;
                ByteArrayOutputStream newBody = new ByteArrayOutputStream();
                writeUleb(newBody, count[0]);
                newBody.write(flags);
                writeUleb(newBody, Math.max(curMin[0], minPages));
                newBody.write(data, restStart, restLen);
                byte[] newBytes = newBody.toByteArray();
                out.write(5);
                writeUleb(out, newBytes.length);
                out.write(newBytes);
                patched = true;
            } else {
                out.write(secId);
                writeUleb(out, bodyLen);
                out.write(data, pos, bodyLen);
            }
            pos += bodyLen;
        }
        return out.toByteArray();
    }

    private static int[] readUleb(byte[] data, int pos) {
        int val = 0;
        int shift = 0;
        while (true) {
            int b = data[pos++] & 0xff;
            val |= (b & 0x7f) << shift;
            if ((b & 0x80) == 0) {
                return new int[] { val, pos };
            }
            shift += 7;
        }
    }

    private static void writeUleb(ByteArrayOutputStream out, int val) {
        int v = val;
        do {
            int b = v & 0x7f;
            v >>>= 7;
            if (v != 0) {
                b |= 0x80;
            }
            out.write(b);
        } while (v != 0);
    }
}
