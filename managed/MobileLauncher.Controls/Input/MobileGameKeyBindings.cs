using System;
using System.Linq;
using System.Text;
using Terraria;
using Terraria.GameInput;

namespace MobileJoystick;

/// <summary>
/// Exposes tModLoader's own keyboard profile in the mobile control editor.
/// Rebinding is delegated to PlayerInput so vanilla and Mod keybinds use the
/// same conflict handling and persistence path as the desktop controls UI.
/// </summary>
internal static class MobileGameKeyBindings
{
    static MobileGameKeyBindings()
    {
        PlayerInput.OnBindingChange += SaveBindings;
    }

    internal static string[] Registered
    {
        get
        {
            var profile = PlayerInput.CurrentProfile;
            if (profile == null || !profile.InputModes.TryGetValue(InputMode.Keyboard, out var configuration))
                return Array.Empty<string>();

            return PlayerInput.KnownTriggers
                .Where(configuration.KeyStatus.ContainsKey)
                .Concat(configuration.KeyStatus.Keys.Where(key => key.Contains('/')))
                .Distinct(StringComparer.Ordinal)
                .ToArray();
        }
    }

    internal static void ListenFor(string trigger)
    {
        if (string.IsNullOrWhiteSpace(trigger))
            return;

        var profile = PlayerInput.CurrentProfile;
        if (profile == null ||
            !profile.InputModes.TryGetValue(InputMode.Keyboard, out var configuration) ||
            !configuration.KeyStatus.ContainsKey(trigger))
            return;

        PlayerInput.ListenFor(trigger, InputMode.Keyboard);
    }

    internal static bool IsListening(string trigger)
        => PlayerInput.CurrentlyRebinding &&
            string.Equals(PlayerInput.ListeningTrigger, trigger, StringComparison.Ordinal);

    internal static string AssignedKeys(string trigger)
    {
        var profile = PlayerInput.CurrentProfile;
        if (profile == null ||
            !profile.InputModes.TryGetValue(InputMode.Keyboard, out var configuration) ||
            !configuration.KeyStatus.TryGetValue(trigger, out var keys) ||
            keys.Count == 0)
            return "-";

        return string.Join(" / ", keys.Select(MobileKeyboardBindings.Label));
    }

    internal static string Label(string trigger)
    {
        if (string.IsNullOrEmpty(trigger))
            return string.Empty;

        if (trigger.Contains('/'))
            return MobileModKeybinds.Label(trigger);

        var label = new StringBuilder(trigger.Length + 8);
        for (int i = 0; i < trigger.Length; i++)
        {
            char current = trigger[i];
            if (i > 0 &&
                char.IsUpper(current) &&
                (char.IsLower(trigger[i - 1]) || char.IsDigit(trigger[i - 1])))
                label.Append(' ');
            else if (i > 0 &&
                char.IsDigit(current) &&
                !char.IsDigit(trigger[i - 1]))
                label.Append(' ');

            label.Append(current);
        }

        return label.ToString();
    }

    private static void SaveBindings()
    {
        Main.SaveSettings();
        PlayerInput.Save();
    }
}
