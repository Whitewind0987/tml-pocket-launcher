using System.Reflection;

namespace MobileLauncher.Bootstrap.Compatibility;

/// <summary>Keeps vanilla resources and the release's overrides in their independent directories.</summary>
internal static class ImportedContentManager
{
    internal static void Configure(Assembly gameAssembly, object game, string contentDirectory)
    {
        const BindingFlags flags = BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic;
        if (gameAssembly.GetType("Terraria.Main", throwOnError: true)!
                .GetField("dedServ", BindingFlags.Static | BindingFlags.Public | BindingFlags.NonPublic)
                ?.GetValue(null) is true)
        {
            return;
        }

        var contentProperty = game.GetType().GetProperty("Content", flags)
            ?? throw new NotSupportedException("The game has no Content manager property.");
        var previous = contentProperty.GetValue(game)
            ?? throw new NotSupportedException("The game Content manager has not been initialized.");
        var provider = previous.GetType().GetProperty("ServiceProvider", flags)!.GetValue(previous);
        var managerType = gameAssembly.GetType("Terraria.ModLoader.Engine.TMLContentManager", throwOnError: true)!;
        var localContent = Path.GetFullPath("Content");
        var vanillaContent = Path.GetFullPath(contentDirectory);
        string[] requiredFonts = ["Combat_Crit", "Combat_Text", "Death_Text", "Item_Stack", "Mouse_Text"];
        var missingFonts = requiredFonts
            .Select(name => Path.Combine(vanillaContent, "Fonts", name + ".xnb"))
            .Where(path => !File.Exists(path) || new FileInfo(path).Length == 0)
            .Select(path => Path.GetRelativePath(vanillaContent, path).Replace(Path.DirectorySeparatorChar, '/'))
            .ToArray();
        Console.WriteLine(
            $"[ImportedContent] VanillaRoot={vanillaContent}; MissingFonts=[{string.Join(",", missingFonts)}]; " +
            $"TmlRoot={localContent}; TmlImagesExists={Directory.Exists(Path.Combine(localContent, "Images"))}.");
        if (missingFonts.Length > 0)
        {
            throw new FileNotFoundException(
                $"Imported Terraria Content is incomplete; missing required font assets: {string.Join(", ", missingFonts)}.",
                Path.Combine(vanillaContent, missingFonts[0].Replace('/', Path.DirectorySeparatorChar)));
        }

        object? overrides = null;
        if (Directory.Exists(Path.Combine(localContent, "Images")))
        {
            overrides = Activator.CreateInstance(managerType, flags, null, [provider, localContent, null], null);
        }

        var manager = Activator.CreateInstance(managerType, flags, null,
            [provider, vanillaContent, overrides], null);
        contentProperty.SetValue(game, manager);
    }
}
