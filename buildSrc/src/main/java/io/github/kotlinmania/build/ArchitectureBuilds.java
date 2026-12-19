package io.github.kotlinmania.build;

import io.github.kotlinmania.build.FeaturePartitionPlugin.FeatureSpec;
import io.github.kotlinmania.build.FeaturePartitionPlugin.FeatureTaskDependencies;
import org.gradle.api.Named;
import org.gradle.api.NamedDomainObjectCollection;
import org.gradle.api.NamedDomainObjectContainer;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.ConfigurationContainer;
import org.gradle.api.file.FileCollection;
import org.gradle.api.file.SourceDirectorySet;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.bundling.AbstractArchiveTask;
import org.gradle.api.tasks.bundling.Jar;
import org.gradle.api.tasks.bundling.Zip;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static io.github.kotlinmania.build.FeaturePartitionPlugin.compilationContainer;
import static io.github.kotlinmania.build.FeaturePartitionPlugin.copyTargetAttributes;
import static io.github.kotlinmania.build.FeaturePartitionPlugin.invokeNoArg;
import static io.github.kotlinmania.build.FeaturePartitionPlugin.invokeOneArg;
import static io.github.kotlinmania.build.FeaturePartitionPlugin.prop;
import static io.github.kotlinmania.build.FeaturePartitionPlugin.setSingleKotlinSrcDir;

/**
 * The builds of a JVM, Android or JavaScript target for one architecture.
 *
 * <p>Such a target's own build has the code that Rust compiles for no architecture in particular, and runs on every
 * processor. A project whose {@code project.features} name an architecture has another whole build of the target, with
 * the code of {@code src/targets/<architecture>} in the place of {@code src/targets/portable}. Whoever uses the library
 * chooses it when they build, by its capability {@code <group>:<name>-<architecture>}.
 */
final class ArchitectureBuilds {
    private static final List<String> SCOPES = List.of("Api", "Implementation", "CompileOnly", "RuntimeOnly");

    private final Project project;
    private final NamedDomainObjectContainer<Object> sourceSets;
    private final FeatureSpec spec;

    private ArchitectureBuilds(Project project, NamedDomainObjectContainer<Object> sourceSets, FeatureSpec spec) {
        this.project = project;
        this.sourceSets = sourceSets;
        this.spec = spec;
    }

    /** Whether {@code spec} names an architecture rather than a feature of the crate. */
    static boolean isArchitecture(FeatureSpec spec) {
        return spec.baseDirRel().equals("src/targets/" + spec.name());
    }

    static void configure(
        Project project,
        NamedDomainObjectContainer<Object> sourceSets,
        NamedDomainObjectCollection<Named> targets,
        FeatureSpec spec,
        Map<String, FeatureTaskDependencies> tasks
    ) {
        ArchitectureBuilds builds = new ArchitectureBuilds(project, sourceSets, spec);
        for (Named target : targets) {
            if (!spec.eligibleTargets().contains(target.getName())) {
                continue;
            }
            if ("android".equals(target.getName())) {
                Named jvm = targets.findByName("jvm");
                if (jvm == null) {
                    project.getLogger().lifecycle("The Android build for " + spec.name() + " is compiled only where the jvm target is enabled too.");
                } else {
                    builds.configureAndroid(target, jvm, tasks.get(target.getName()));
                }
            } else if (Set.of("jvm", "js").contains(target.getName())) {
                builds.configure(target, tasks.get(target.getName()));
            }
        }
    }

    /**
     * Android's target has the one library and its tests for compilations, and takes no others. What Android runs is JVM
     * bytecode, so the {@code jvm} target compiles this build, against Android's own libraries.
     */
    private void configureAndroid(Named android, Named jvm, FeatureTaskDependencies tasks) {
        Object main = compilationContainer(android).getByName("main");
        Object build = compilationContainer(jvm).create("feature" + spec.capName() + "Android");
        mirrorLeaf(main, build, "Main", "android");
        Object from = ((TaskProvider<?>) invokeNoArg(main, "getCompileTaskProvider")).get();
        Object to = ((TaskProvider<?>) invokeNoArg(build, "getCompileTaskProvider")).get();
        invokeOneArg(build, "setCompileDependencyFiles", project.files(invokeNoArg(from, "getLibraries")));
        for (String option : List.of("getModuleName", "getJvmTarget")) {
            copyOption(invokeNoArg(from, "getCompilerOptions"), invokeNoArg(to, "getCompilerOptions"), option);
        }
        exposeAndroid(android, build);
        tasks.compile().add(invokeNoArg(build, "getCompileTaskProvider"));
    }

    @SuppressWarnings("unchecked")
    private static void copyOption(Object from, Object to, String getter) {
        ((Property<Object>) invokeNoArg(to, getter)).set((Property<Object>) invokeNoArg(from, getter));
    }

    private void configure(Named target, FeatureTaskDependencies tasks) {
        NamedDomainObjectContainer<Object> compilations = compilationContainer(target);
        Object main = compilations.getByName("main");
        Object build = compilations.create("feature" + spec.capName());
        mirrorLeaf(main, build, "Main", target.getName());
        // The crate's features are compiled with the target's own build and run with any of its builds, so what is
        // internal has the same names in each.
        Property<String> moduleName = moduleName(build);
        moduleName.set(moduleName(main));
        expose(target, build);
        tasks.compile().add(compileTask(target, build));

        Object test = compilations.findByName("test");
        if (test != null) {
            Object buildTest = compilations.create("feature" + spec.capName() + "Test");
            invokeOneArg(buildTest, "associateWith", build);
            mirrorLeaf(test, buildTest, "Test", target.getName());
            tasks.compile().add(compileTask(target, buildTest));
            boolean runsHere = isHostArchitecture(spec.name());
            if (runsHere) {
                FeaturePartitionPlugin.registerFeatureTestTasks(project, target, spec, buildTest, tasks);
            } else if ("jvm".equals(target.getName())) {
                // kotlin.test takes its JUnit half from the run of a compilation, so the tests compile only with one.
                FeatureTaskDependencies foreign = new FeatureTaskDependencies();
                FeaturePartitionPlugin.registerFeatureTestTasks(project, target, spec, buildTest, foreign);
                foreign.test().forEach(run -> ((TaskProvider<?>) run).configure(task ->
                    task.onlyIf("this machine runs " + spec.name(), ignored -> false)
                ));
            }
        }
    }

    private Object compileTask(Named target, Object compilation) {
        Object task = invokeNoArg(compilation, "getCompileTaskProvider");
        if (!"jvm".equals(target.getName())) {
            FeaturePartitionPlugin.wireWebYarnLockDependency(project, target.getName(), task);
        }
        return task;
    }

    @SuppressWarnings("unchecked")
    private static Property<String> moduleName(Object compilation) {
        Object task = ((TaskProvider<?>) invokeNoArg(compilation, "getCompileTaskProvider")).get();
        return (Property<String>) invokeNoArg(invokeNoArg(task, "getCompilerOptions"), "getModuleName");
    }

    /** Gives {@code build} the sources and dependencies of {@code original}, with the code of the architecture. */
    private void mirrorLeaf(Object original, Object build, String suffix, String targetName) {
        Object from = invokeNoArg(original, "getDefaultSourceSet");
        Object leaf = invokeNoArg(build, "getDefaultSourceSet");
        mirrorInto(from, leaf, suffix);
        Object architecture = architectureSourceSet(suffix);
        if (architecture != null) {
            invokeOneArg(leaf, "dependsOn", architecture);
            String group = project.file("Main".equals(suffix) ? spec.mainRelPath() : spec.testRelPath()).getName();
            kotlin(leaf).srcDir(spec.baseDirRel() + "/ffi/" + group + "/" + targetName + suffix + "/kotlin");
        }
    }

    /** The source set of this build that has what {@code original} has in the target's own. */
    private Object mirror(Object original, String suffix) {
        String name = mirroredName(original);
        Object existing = sourceSets.findByName(name);
        if (existing != null) {
            return existing;
        }
        Object copy = sourceSets.create(name);
        mirrorInto(original, copy, suffix);
        return copy;
    }

    private String mirroredName(Object original) {
        String name = ((Named) original).getName();
        return "feature" + spec.capName() + name.substring(0, 1).toUpperCase(Locale.ROOT) + name.substring(1);
    }

    private void mirrorInto(Object original, Object copy, String suffix) {
        mirrorFiles(kotlin(original), kotlin(copy));
        mirrorFiles((SourceDirectorySet) invokeNoArg(original, "getResources"), (SourceDirectorySet) invokeNoArg(copy, "getResources"));
        ConfigurationContainer configurations = project.getConfigurations();
        for (String scope : SCOPES) {
            String getter = "get" + scope + "ConfigurationName";
            Configuration from = configurations.getByName((String) invokeNoArg(original, getter));
            configurations.getByName((String) invokeNoArg(copy, getter)).extendsFrom(from);
        }
        for (Object parent : new ArrayList<>((Collection<?>) invokeNoArg(original, "getDependsOn"))) {
            if (!((Named) parent).getName().equals("portable" + suffix)) {
                invokeOneArg(copy, "dependsOn", mirror(parent, suffix));
            }
        }
    }

    private void mirrorFiles(SourceDirectorySet from, SourceDirectorySet to) {
        String portable = project.file("src/targets/portable").getAbsolutePath() + "/";
        FileCollection folders = from.getSourceDirectories().filter(folder -> !(folder.getAbsolutePath() + "/").startsWith(portable));
        to.setSrcDirs(List.of(folders));
        to.exclude(from.getExcludes());
    }

    /** The source set with the architecture's own code, above those of each target, or null where there is none. */
    private Object architectureSourceSet(String suffix) {
        String folder = ("Main".equals(suffix) ? spec.mainRelPath() : spec.testRelPath()) + "/kotlin";
        if (!project.file(folder).isDirectory()) {
            return null;
        }
        String name = "feature" + spec.capName() + suffix;
        Object existing = sourceSets.findByName(name);
        if (existing != null) {
            return existing;
        }
        Object architecture = sourceSets.create(name);
        setSingleKotlinSrcDir(architecture, folder);
        invokeOneArg(architecture, "dependsOn", mirror(sourceSets.getByName("common" + suffix), suffix));
        return architecture;
    }

    private static SourceDirectorySet kotlin(Object sourceSet) {
        return (SourceDirectorySet) invokeNoArg(sourceSet, "getKotlin");
    }

    /** Packages Android's library with the classes of {@code build}, and the native libraries of this architecture alone. */
    private void exposeAndroid(Named android, Object build) {
        String name = "androidFeature" + spec.capName();
        String abi = "aarch64".equals(spec.name()) ? "arm64-v8a" : spec.name();
        TaskProvider<Jar> classes = project.getTasks().register(name + "Classes", Jar.class, jar -> {
            jar.setDescription("Packages the classes of the android build for " + spec.name() + ".");
            jar.getDestinationDirectory().set(project.getLayout().getBuildDirectory().dir("intermediates/" + name));
            jar.getArchiveFileName().set("classes.jar");
            jar.from(invokeNoArg(invokeNoArg(build, "getOutput"), "getAllOutputs"));
            jar.exclude("META-INF/*.kotlin_module.lock");
        });
        FileCollection library = project.files(project.getTasks().matching(task -> "bundleAndroidMainAar".equals(task.getName())));
        offer(android, project.getTasks().register(name + "Aar", Zip.class, aar -> {
            aar.setGroup("build");
            aar.setDescription("Packages the android build for " + spec.name() + ".");
            aar.getDestinationDirectory().set(project.getLayout().getBuildDirectory().dir("outputs/aar"));
            aar.getArchiveFileName().set(project.getName() + "-feature-" + spec.name() + ".aar");
            aar.dependsOn(library);
            aar.from(project.provider(() -> project.zipTree(library.getSingleFile())), entries -> {
                entries.exclude("classes.jar");
                entries.exclude(entry -> {
                    String[] path = entry.getRelativePath().getSegments();
                    return path.length > 1 && path[0].equals("jni") && !path[1].equals(abi);
                });
            });
            aar.from(classes);
        }));
    }

    private Configuration elements(Named target, String usage) {
        return project.getConfigurations().getByName((String) invokeNoArg(target, "get" + usage + "ElementsConfigurationName"));
    }

    /** Offers the build in the place of the target's own, for compiling and for running. */
    private void expose(Named target, Object build) {
        boolean jvm = "jvm".equals(target.getName());
        String name = target.getName() + "Feature" + spec.capName();
        Object contents = invokeNoArg(invokeNoArg(build, "getOutput"), "getAllOutputs");
        offer(target, project.getTasks().register(name + (jvm ? "Jar" : "Klib"), Jar.class, jar -> {
            jar.setGroup("build");
            jar.setDescription("Packages the " + target.getName() + " build for " + spec.name() + ".");
            jar.getDestinationDirectory().set(project.getLayout().getBuildDirectory().dir("libs"));
            jar.getArchiveClassifier().set(target.getName() + "-feature-" + spec.name());
            if (!jvm) {
                jar.getArchiveExtension().set("klib");
            }
            jar.from(contents);
        }));
    }

    private void offer(Named target, TaskProvider<? extends AbstractArchiveTask> archive) {
        String name = target.getName() + "Feature" + spec.capName();
        String publishName = prop(project, "project.name", project.getName());
        for (String usage : List.of("Api", "Runtime")) {
            Configuration original = elements(target, usage);
            project.getConfigurations().create(name + usage + "Elements", variant -> {
                variant.setCanBeConsumed(true);
                variant.setCanBeResolved(false);
                variant.extendsFrom(original.getExtendsFrom().toArray(Configuration[]::new));
                variant.getOutgoing().capability(project.getGroup() + ":" + publishName + "-" + spec.name() + ":" + project.getVersion());
                copyTargetAttributes(original.getAttributes(), variant.getAttributes());
                variant.getOutgoing().artifact(archive);
            });
        }
    }

    /** Whether this machine can load the native library of {@code architecture}. */
    private static boolean isHostArchitecture(String architecture) {
        String host = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        return switch (architecture) {
            case "aarch64" -> host.equals("aarch64") || host.equals("arm64");
            case "x86_64" -> host.equals("x86_64") || host.equals("amd64");
            default -> false;
        };
    }
}
