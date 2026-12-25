using System;
using Terraria;
using System.Collections.Generic;
using System.IO;
using Newtonsoft.Json;

namespace MobileJoystick;

public enum MobileControlLayoutMode { Simple, Advanced, Custom }
public enum MobileHotbarOrientation { Vertical, Horizontal }
public enum MobileHotbarStyle { FollowLayout, Vertical, Horizontal }
public enum MobileTargetLockPriority { Nearest, NearCursor }
public enum MobileBossBarMode { Adaptive, Compact, Default }
public enum MobileAimMode { ByCategory = 0, AimAndUse = 1 }
public enum MobileCursorStyle {
	Vanilla = 0,
	DottedDiagonalCross = 2,
	[System.Runtime.Serialization.EnumMember(Value = "BreathingRing")] // Also accept the old name in hand-edited profiles.
	TickedRing = 13,
	HeldItemFlame = 14
}

public class MobileJoystickConfig
{
	internal const MobileControlLayoutMode DefaultControlLayout = MobileControlLayoutMode.Advanced;
	private const int MaxProfileBytes = 2 * 1024 * 1024;

	public static MobileJoystickConfig Instance { get; private set; }


	private static string ConfigPath => Path.Combine(Main.SavePath, "MobileControls.json");
	[JsonExtensionData]
	internal IDictionary<string, Newtonsoft.Json.Linq.JToken> Extra { get; set; }

	[System.Runtime.Serialization.OnDeserialized]
	private void DiscardRetiredSettings(System.Runtime.Serialization.StreamingContext context)
	{
		// Older profiles can contain these keys. Do not write them back as extension data.
		Extra?.Remove("CursorThickness");
		Extra?.Remove("ModUiScale");
		Extra?.Remove("ModUIScale");
		Extra?.Remove("SingleTapLeftClick");
		Extra?.Remove("EnableTouchInput");
		Extra?.Remove("EnableMouseFallback");
		Extra?.Remove("ShowMouseCursor");
	}

	internal string ActiveLayoutPackId => Extra?.TryGetValue("LauncherActiveLayoutPack", out var id) == true ? id.ToString() : null;

	internal static void Load()
	{
		string legacy = Path.Combine(Main.SavePath, "ModConfigs", "MobileJoystick_MobileJoystickConfig.json");
		string path = File.Exists(ConfigPath) ? ConfigPath : legacy;
		var config = new MobileJoystickConfig();
		try {
			if (File.Exists(path) && new FileInfo(path).Length <= MaxProfileBytes)
				JsonConvert.PopulateObject(File.ReadAllText(path), config, new JsonSerializerSettings { MaxDepth = 40 });
		}
		catch (Exception error) when (error is IOException or JsonException) {
			MobileControlsSession.Logger.Warn("Could not read mobile controls settings", error);
			config = new MobileJoystickConfig();
		}
		// Previous profiles serialized both defaults. Migrate each size independently.
		if (config.CursorSizeVersion < 1) {
			if (config.AimReticleSize == 28f) config.AimReticleSize = DefaultCursorSize;
			if (config.AimCrosshairSize == 36f) config.AimCrosshairSize = DefaultCursorSize;
			config.CursorSizeVersion = 1;
		}
		MobileCustomControls.Validate(config.EditedSimple);
		MobileCustomControls.Validate(config.EditedAdvanced);
		config.Apply();
		if (!config.BrightCursorApplied) {
			ApplyBrightCursor(config);
			// Publish the migration marker only after Terraria has saved both colors.
			if (Main.SaveSettings()) {
				config.BrightCursorApplied = true;
				try { config.SaveFromMobileMenu(); }
				catch (IOException error) { MobileControlsSession.Logger.Warn("Could not save the bright cursor preference", error); }
			}
		}
	}

	private static void ApplyBrightCursor(MobileJoystickConfig config)
	{
		var white = Microsoft.Xna.Framework.Color.White;
		Main.mouseColorSlider.SetHSL(white);
		Main.mouseBorderColorSlider.SetHSL(white);
		Main.mouseColorSlider.Alpha = Main.mouseBorderColorSlider.Alpha = 1f;
		Main.mouseColor = Main.MouseBorderColor = white;
		config.CursorOpacity = 1f;
	}

	[JsonProperty]
	private bool BrightCursorApplied { get; set; }

	internal void SaveFromMobileMenu()
	{
		string path = ConfigPath;
		Directory.CreateDirectory(Path.GetDirectoryName(path));
		string temporary = path + "." + Guid.NewGuid().ToString("N") + ".tmp";
		try {
			byte[] profile = System.Text.Encoding.UTF8.GetBytes(JsonConvert.SerializeObject(this, Formatting.None));
			if (profile.Length > MaxProfileBytes) throw new IOException("The mobile control profile exceeds 2 MiB.");
			File.WriteAllBytes(temporary, profile);
			File.Move(temporary, path, true);
		}
		finally { if (File.Exists(temporary)) File.Delete(temporary); }
	}

	[JsonIgnore]
	public bool EnableMobileControls { get; set; } = true;

	[JsonIgnore]
	public bool UseMobileInventory { get; set; } = true;

	public bool EnablePinchZoom { get; set; } = true;

	public bool HideGameControls { get; set; } = false;

	public bool AutoHideControlsForKeyboardMouse { get; set; } = true;

	public bool HideSystemMousePointer { get; set; } = true;

	internal void SetHideSystemMousePointer(bool hide)
	{
		HideSystemMousePointer = hide;
		MobileTouchInput.PublishSystemMousePointerPreference(hide);
	}

	public bool QuickStackToNearbyChests { get; set; } = true;

	public bool JoystickUpJumps { get; set; } = true;

	public bool MoveStickAim { get; set; } = true;

	public bool ShowTopButtons { get; set; } = true;

	public bool ShowModHotkeyWheel { get; set; } = true;

	[JsonIgnore]
	public bool UseMobileMinimap { get; set; } = true;

	public bool LargeMinimap { get; set; }
	public MobileHotbarStyle HotbarStyle { get; set; }

	public bool InventoryCameraShift { get; set; } = true;
	public bool FitBossBars { get; set; } = true;
	public float BossBarWidth { get; set; } = .22f;
	public float BossBarLift { get; set; }
	public MobileBossBarMode BossBarMode { get; set; } = MobileBossBarMode.Adaptive;
	public bool CompactPocketBossBar { get; set; }
	public int PerformanceHudDetail { get; set; } = 1;

	public MobileControlLayoutMode ControlLayout { get; set; } = DefaultControlLayout;

	// The launcher replaces this field when applying a pack. Keep the user's choice separate.
	public MobileHotbarOrientation HotbarOrientation { get; set; } = MobileHotbarOrientation.Vertical;
	internal MobileHotbarMode HotbarMode => new(HotbarStyle, HotbarOrientation);

	public MobileTargetLockPriority TargetLockPriority { get; set; } = MobileTargetLockPriority.Nearest;

	public int ActiveCustomPresetIndex { get; set; } = 0;

	// Editing a built-in layout must never overwrite one of the four custom presets.
	[JsonProperty(NullValueHandling = NullValueHandling.Ignore)]
	public MobileCustomPreset EditedSimple { get; set; }
	[JsonProperty(NullValueHandling = NullValueHandling.Ignore)]
	public MobileCustomPreset EditedAdvanced { get; set; }

	internal MobileCustomPreset EditedLayout(MobileControlLayoutMode mode) =>
		mode == MobileControlLayoutMode.Simple ? EditedSimple : mode == MobileControlLayoutMode.Advanced ? EditedAdvanced : null;

	internal void SetEditedLayout(MobileControlLayoutMode mode, MobileCustomPreset preset)
	{
		if (mode == MobileControlLayoutMode.Simple) EditedSimple = preset;
		else if (mode == MobileControlLayoutMode.Advanced) EditedAdvanced = preset;
	}

	public System.Collections.Generic.List<MobileCustomPreset> CustomPresets { get; set; } = new();

	// Old saves and shipped layout packs supply the initial layout for every slot.
	// Editors clone it on entry. Only an applied edit creates an override.
	[JsonProperty("InterfaceLayout", NullValueHandling = NullValueHandling.Ignore)]
	private MobileInterfaceLayoutProfile InitialInterfaceLayout { get; set; }

	[JsonProperty(NullValueHandling = NullValueHandling.Ignore)]
	private Dictionary<string, MobileInterfaceLayoutProfile> InterfaceLayouts { get; set; }

	private static readonly string[] CustomLayoutKeys = { "Custom1", "Custom2", "Custom3", "Custom4" };
	private static string LayoutKey(MobileControlLayoutMode mode, int slot) => mode switch {
		MobileControlLayoutMode.Simple => "Simple",
		MobileControlLayoutMode.Custom => CustomLayoutKeys[Math.Clamp(slot, 0, CustomLayoutKeys.Length - 1)],
		_ => "Advanced"
	};

	internal MobileInterfaceLayoutProfile InterfaceLayoutFor(MobileControlLayoutMode mode, int slot)
		=> InterfaceLayouts?.GetValueOrDefault(LayoutKey(mode, slot)) ?? InitialInterfaceLayout;

	internal MobileInterfaceLayoutProfile InterfaceOverride
		=> InterfaceLayouts?.GetValueOrDefault(LayoutKey(ControlLayout, ActiveCustomPresetIndex));

	[JsonIgnore]
	public MobileInterfaceLayoutProfile InterfaceLayout {
		get => InterfaceOverride ?? InitialInterfaceLayout;
		set {
			string key = LayoutKey(ControlLayout, ActiveCustomPresetIndex);
			if (value != null) (InterfaceLayouts ??= new(StringComparer.Ordinal))[key] = value;
			else if (InterfaceLayouts?.Remove(key) == true && InterfaceLayouts.Count == 0) InterfaceLayouts = null;
		}
	}

	public bool EditorSnap { get; set; } = true;
	public float EditorToolbarScale { get; set; } = 1f;
	public float? EditorToolbarX { get; set; }
	public float? EditorToolbarY { get; set; }

	internal readonly record struct PanelPlacement(float X, float Y, float Scale);
	[JsonProperty] internal PanelPlacement? KeyboardPanelPlacement { get; set; }
	[JsonProperty] internal PanelPlacement? MousePanelPlacement { get; set; }

	internal const string PcLayoutPackId = "041949c1-46a0-3068-9da9-b46c58d4894a";
	internal const string PeLayoutPackId = "227b1d9c-d7c8-3f61-9974-b871c971b2f1";
	internal const string CalamityLayoutPackId = "90019757-4f04-32c0-850c-b0d7b0f6f3a4";
	internal bool IsDefaultLayoutPack => ActiveLayoutPackId is PcLayoutPackId or PeLayoutPackId or CalamityLayoutPackId;
	internal const float MinControlScale = .6f;
	internal float MaxControlScale => IsDefaultLayoutPack ? 2.5f : 2f;
	// Keep the stored physical multiplier so existing layouts retain their button dimensions.
	private float? controlScale;
	public float ControlScale {
		get => controlScale ?? (IsDefaultLayoutPack ? 2f : 1.8f);
		set => controlScale = value;
	}

	public float Opacity { get; set; } = 0.78f;

	// Multiplies every menu, inventory and HUD label. The phone reference uses a
	// larger body size than the old 0.65-0.9 multipliers produced.
	public float UIFontScale { get; set; } = 1.18f;

	public int EdgePadding { get; set; } = 18;


	public float LeftStickOffsetX { get; set; } = 0;

	public float LeftStickOffsetY { get; set; } = 0;

	public float RightStickOffsetX { get; set; } = 0;

	public float RightStickOffsetY { get; set; } = 0;

	public float JoystickDeadzone { get; set; } = 0.25f;

	public int AimDistance { get; set; } = 440;

	public bool LimitCursorRange { get; set; } = true;

	public float CursorSensitivity { get; set; } = 1f;

	// Older profiles have only CursorSensitivity. Apply freezes that initial value on load.
	private float? crosshairSensitivity;
	public float CrosshairSensitivity {
		get => crosshairSensitivity ?? CursorSensitivity;
		set => crosshairSensitivity = value;
	}

	public float CursorOpacity { get; set; } = 1f;

	public MobileAimMode AimMode { get; set; } = MobileAimMode.AimAndUse;

	public bool WeaponSmartCursor { get; set; } = true;
	public bool ToolSmartCursor { get; set; } = true;
	public bool PlaceableSmartCursor { get; set; } = false;

	public MobileCursorStyle CursorStyle { get; set; } = MobileCursorStyle.Vanilla;

	[JsonProperty]
	private int CursorSizeVersion { get; set; }

	internal const float DefaultCursorSize = 36f;

	public float AimReticleSize { get; set; } = DefaultCursorSize;

	public float AimCrosshairSize { get; set; } = DefaultCursorSize;

	internal MobileJoystickConfig ForDefaultLayout()
	{
		var settings = (MobileJoystickConfig)MemberwiseClone();
		settings.ControlLayout = DefaultControlLayout;
		settings.EditedSimple = settings.EditedAdvanced = null;
		return settings;
	}

	// Offsets are fractions of the viewport relative to the default status text anchor.
	public float StatusTextOffsetX { get; set; }
	public float StatusTextOffsetY { get; set; }
	public float StatusTextScale { get; set; } = 1f;

	internal void NormalizeBossBar()
	{
		BossBarWidth = MobileBossBarLayout.Width(BossBarWidth);
		BossBarLift = MobileBossBarLayout.Lift(BossBarLift);
		if (!Enum.IsDefined(BossBarMode)) BossBarMode = MobileBossBarMode.Adaptive;
		if (CompactPocketBossBar) {
			if (BossBarMode == MobileBossBarMode.Adaptive) BossBarMode = MobileBossBarMode.Compact;
			CompactPocketBossBar = false;
		}
	}

	internal void Apply()
	{
		if (!Enum.IsDefined(TargetLockPriority)) TargetLockPriority = MobileTargetLockPriority.Nearest;
		if (!Enum.IsDefined(AimMode)) AimMode = MobileAimMode.AimAndUse;
		if (!Enum.IsDefined(CursorStyle)) CursorStyle = MobileCursorStyle.Vanilla;
		if (!Enum.IsDefined(HotbarOrientation)) HotbarOrientation = MobileHotbarOrientation.Vertical;
		if (!Enum.IsDefined(HotbarStyle)) HotbarStyle = MobileHotbarStyle.FollowLayout;
		EdgePadding = Math.Clamp(EdgePadding, 0, 96);
		CursorSensitivity = float.IsFinite(CursorSensitivity) ? Math.Clamp(CursorSensitivity, .25f, 3f) : 1f;
		CrosshairSensitivity = float.IsFinite(CrosshairSensitivity) ? Math.Clamp(CrosshairSensitivity, .25f, 3f) : CursorSensitivity;
		CursorOpacity = Math.Clamp(CursorOpacity, .4f, 1f);
		AimReticleSize = Math.Clamp(AimReticleSize, 12f, 80f);
		AimCrosshairSize = Math.Clamp(AimCrosshairSize, 12f, 80f);
		StatusTextOffsetX = float.IsFinite(StatusTextOffsetX) ? Math.Clamp(StatusTextOffsetX, -.5f, .5f) : 0f;
		StatusTextOffsetY = float.IsFinite(StatusTextOffsetY) ? Math.Clamp(StatusTextOffsetY, -.705f, .295f) : 0f;
		StatusTextScale = float.IsFinite(StatusTextScale) ? Math.Clamp(StatusTextScale, .5f, 2f) : 1f;
		EnableMobileControls = true;
		UseMobileInventory = true;
		UseMobileMinimap = true;
		ControlScale = Math.Clamp(ControlScale, MinControlScale, MaxControlScale);
		NormalizeBossBar();

		UIFontScale = Math.Clamp(UIFontScale, 0.9f, 1.4f);

		LeftStickOffsetX = Math.Clamp(LeftStickOffsetX, -800f, 800f);
		LeftStickOffsetY = Math.Clamp(LeftStickOffsetY, -800f, 800f);
		RightStickOffsetX = Math.Clamp(RightStickOffsetX, -800f, 800f);
		RightStickOffsetY = Math.Clamp(RightStickOffsetY, -800f, 800f);

		Instance = this;
		MobileTouchInput.PublishSystemMousePointerPreference(HideSystemMousePointer);
		InitialInterfaceLayout?.Validate();
		if (InterfaceLayouts != null) {
			foreach (string key in new List<string>(InterfaceLayouts.Keys)) {
				if (InterfaceLayouts[key] == null || key is not ("Simple" or "Advanced") && Array.IndexOf(CustomLayoutKeys, key) < 0)
					InterfaceLayouts.Remove(key);
				else InterfaceLayouts[key].Validate();
			}
		}
		MobileCustomControls.EnsureInitialized(this);
	}
}
