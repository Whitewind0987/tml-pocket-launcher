using System.Reflection;
using System.Runtime.InteropServices;
using System.Runtime.Loader;
using MobileLauncher.Bootstrap.Compatibility;
using MobileLauncher.Bootstrap.Platform;
using Mono.Cecil;
using Mono.Cecil.Cil;
using MonoMod.RuntimeDetour;
using MonoMod.Utils;

namespace MobileLauncher.Bootstrap.Runtime;

public sealed class TmlLoaderEntrypoint
{
    private static Hook? _loggingHooksBypass;
    private int _started;

    public int Launch(
        string assemblyPath,
        string[] arguments,
        string workingDirectory,
        IAndroidBridge androidBridge)
    {
        if (Interlocked.Exchange(ref _started, 1) != 0)
        {
            throw new InvalidOperationException("tModLoader can only be launched once per CoreCLR process.");
        }

        if (!File.Exists(assemblyPath))
        {
            throw new BootstrapStageException(BootstrapStage.Validation, $"tModLoader assembly was not found: {assemblyPath}");
        }

        Directory.CreateDirectory(workingDirectory);
        Directory.SetCurrentDirectory(workingDirectory);

        try
        {
            var assemblyDirectory = Path.GetDirectoryName(Path.GetFullPath(assemblyPath))!;
            var monoModPath = Path.Combine(AppContext.BaseDirectory, "MonoMod.Android");
            Environment.SetEnvironmentVariable("MONOMOD_PATH", monoModPath);
            using var dependencies = new GameAssemblyResolver(assemblyDirectory, monoModPath);
            if (IsAndroidRuntime())
            {
                ConfigureMonoModJitPath();
                PatchMonoModJitPathLookup(monoModPath);
            }
            Assembly assembly = AssemblyLoadContext.Default.LoadFromAssemblyPath(Path.GetFullPath(assemblyPath));
            ApplyAndroidCompatibilityPatch(assembly);
            using var platformServices = AndroidPlatformServiceProxy.TryConfigure(assembly, androidBridge);
            using var mobilePatches = IsAndroidRuntime() ? LoadBundledPatches(assembly, androidBridge) : null;
            using var mobileControls = IsAndroidRuntime() ? LoadBundledControls() : null;
            using var importedCompatibility = IsAndroidRuntime()
                ? new ImportedGameCompatibility(assembly, androidBridge, platformServices is null)
                : null;
            LogPlatformConfiguration(androidBridge, platformServices is not null);
            MethodInfo? entryPoint = assembly.EntryPoint;
            if (entryPoint is null)
            {
                throw new BootstrapStageException(BootstrapStage.Runtime, "tModLoader assembly has no entry point.");
            }

            object? result = entryPoint.GetParameters().Length == 0
                ? entryPoint.Invoke(null, null)
                : entryPoint.Invoke(null, new object?[] { arguments });
            return result is int exitCode ? exitCode : 0;
        }
        catch (TargetInvocationException exception) when (exception.InnerException is not null)
        {
            throw new BootstrapStageException(BootstrapStage.Game, "tModLoader entry point failed.", exception.InnerException);
        }
    }

    private static IDisposable LoadBundledPatches(Assembly game, IAndroidBridge bridge)
    {
        // Only this fixed APK-owned path may provide executable patches.
        var path = Path.Combine(AppContext.BaseDirectory, "MobileLauncher.Patches.dll");
        var patches = AssemblyLoadContext.Default.LoadFromAssemblyPath(path);
        var entry = patches.GetType("MobileLauncher.Patches.PatchSession", true)!
            .GetMethod("Initialize", BindingFlags.Public | BindingFlags.Static)!;
        return (IDisposable)entry.Invoke(null, new object[] { game, bridge })!;
    }

    private static IDisposable LoadBundledControls()
    {
        var path = Path.Combine(AppContext.BaseDirectory, "MobileLauncher.Controls.dll");
        var controls = AssemblyLoadContext.Default.LoadFromAssemblyPath(path);
        var initialize = controls.GetType("MobileJoystick.MobileControlsSession", true)!
            .GetMethod("Initialize", BindingFlags.Public | BindingFlags.Static)!;
        return (IDisposable)initialize.Invoke(null, null)!;
    }

    private static void LogPlatformConfiguration(IAndroidBridge bridge, bool servicesConfigured)
    {
        var platformType = Type.GetType("ReLogic.OS.Platform, ReLogic", throwOnError: false);
        var isAndroid = platformType?.GetProperty("IsAndroid", BindingFlags.Public | BindingFlags.Static)
            ?.GetValue(null) as bool? ?? false;
        Console.WriteLine(
            $"[MobileLauncher.Bootstrap] PlatformType={(isAndroid ? "Android" : "Other")}; " +
            $"files={bridge.FilesDirectory}; cache={bridge.CacheDirectory}; " +
            $"platformServicesConfigured={servicesConfigured}");
    }

    private static void ApplyAndroidCompatibilityPatch(Assembly assembly)
    {
        if (!IsAndroidRuntime())
        {
            return;
        }

        ConfigureMonoModArchitecture(RuntimeInformation.ProcessArchitecture);
        var loggingHooks = assembly.GetType("Terraria.ModLoader.Engine.LoggingHooks");
        var initialize = loggingHooks?.GetMethod(
            "Init",
            BindingFlags.Static | BindingFlags.NonPublic);
        if (initialize is null)
        {
            throw new BootstrapStageException(BootstrapStage.Runtime, "tModLoader LoggingHooks.Init was not found.");
        }

        _loggingHooksBypass = new Hook(initialize, new Action<Action>(SkipUnsupportedAndroidLoggingHooks));
        Console.WriteLine("[MobileLauncher.Bootstrap] Applied Android LoggingHooks MonoMod hook.");
    }

    private static void SkipUnsupportedAndroidLoggingHooks(Action original)
    {
    }

    private static void ConfigureMonoModArchitecture(Architecture processArchitecture)
    {
        var expected = processArchitecture switch
        {
            Architecture.Arm64 => ArchitectureKind.Arm64,
            Architecture.X64 => ArchitectureKind.x86_64,
            _ => throw new PlatformNotSupportedException($"Unsupported Android process architecture: {processArchitecture}")
        };
        var detected = PlatformDetection.Architecture;
        if (detected == expected) return;

        // The bundled MonoMod caches the kernel's platform string before creating
        // its first PlatformTriple. The running CoreCLR knows its own instruction set.
        var field = typeof(PlatformDetection).GetField("arch", BindingFlags.NonPublic | BindingFlags.Static);
        if (field?.FieldType != typeof(ArchitectureKind))
            throw new PlatformNotSupportedException($"Cannot correct MonoMod architecture {detected} to {expected}.");
        field.SetValue(null, expected);
        Console.WriteLine($"[MobileLauncher.Bootstrap] Corrected MonoMod architecture {detected} to {expected}.");
    }

    private static void ConfigureMonoModJitPath()
    {
        var runtimeRoot = Environment.GetEnvironmentVariable("DOTNET_ROOT");
        if (string.IsNullOrWhiteSpace(runtimeRoot))
        {
            throw new PlatformNotSupportedException("DOTNET_ROOT is not set; cannot locate the Android CoreCLR JIT.");
        }

        var frameworkRoot = Path.Combine(runtimeRoot, "shared", "Microsoft.NETCore.App");
        string? mappedJitPath = null;
        try
        {
            mappedJitPath = File.ReadLines("/proc/self/maps")
                .Select(line => line.IndexOf('/') is var slash && slash >= 0 ? line[slash..].Trim() : null)
                .Where(path => path is not null)
                .Select(path => path!.EndsWith(" (deleted)", StringComparison.Ordinal)
                    ? path[..^" (deleted)".Length]
                    : path)
                .FirstOrDefault(path => Path.GetFileName(path) == "libclrjit.so" && File.Exists(path));
        }
        catch (IOException)
        {
            // Fall back to the extracted runtime path if Android hides procfs mappings.
        }

        var jitPath = mappedJitPath ?? Directory.EnumerateFiles(frameworkRoot, "libclrjit.so", SearchOption.AllDirectories)
            .Select(Path.GetFullPath)
            .FirstOrDefault();
        if (jitPath is null)
        {
            throw new PlatformNotSupportedException($"Could not find libclrjit.so under {frameworkRoot}.");
        }

        Environment.SetEnvironmentVariable("MONOMOD_JitPath", jitPath);
        Console.WriteLine($"[MobileLauncher.Bootstrap] Set MonoMod JitPath to {jitPath} " +
            $"(from process maps: {mappedJitPath is not null}).");
    }

    private static void PatchMonoModJitPathLookup(string monoModPath)
    {
        var corePath = Path.Combine(monoModPath, "MonoMod.Core.dll");
        var patchedPath = corePath + ".patched";
        using (var module = ModuleDefinition.ReadModule(corePath, new ReaderParameters { InMemory = true }))
        {
            var type = module.GetType("MonoMod.Core.Platforms.Runtimes.CoreBaseRuntime")
                ?? throw new PlatformNotSupportedException("MonoMod CoreBaseRuntime was not found.");
            var method = type.Methods.SingleOrDefault(candidate => candidate.Name == "GetClrJitPath" && candidate.Parameters.Count == 0)
                ?? throw new PlatformNotSupportedException("MonoMod GetClrJitPath was not found.");
            method.Body.Instructions.Clear();
            method.Body.ExceptionHandlers.Clear();
            method.Body.Variables.Clear();
            method.Body.InitLocals = false;
            method.Body.MaxStackSize = 1;
            var environmentLookup = module.ImportReference(typeof(Environment).GetMethod(
                nameof(Environment.GetEnvironmentVariable), new[] { typeof(string) })!);
            var il = method.Body.GetILProcessor();
            il.Append(Instruction.Create(OpCodes.Ldstr, "MONOMOD_JitPath"));
            il.Append(Instruction.Create(OpCodes.Call, environmentLookup));
            il.Append(Instruction.Create(OpCodes.Ret));
            module.Write(patchedPath);
        }

        File.Move(patchedPath, corePath, overwrite: true);
        Console.WriteLine("[MobileLauncher.Bootstrap] Patched MonoMod to use the configured Android JIT path.");
    }

    private static bool IsAndroidRuntime() => OperatingSystem.IsAndroid() ||
        !string.IsNullOrWhiteSpace(Environment.GetEnvironmentVariable("ANDROID_ROOT"));
}
