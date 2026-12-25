using MobileJoystick;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using Microsoft.Xna.Framework.Input;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using Terraria.UI;

int checks = 0;
void Check(bool success, string message)
{
    if (!success) throw new InvalidOperationException(message);
    checks++;
}

foreach (var locale in new[] { "en-US", "zh-Hans", "ru-RU", "es-ES", "pt-BR" })
{
    var label = MobileControlsText.Format(locale, "Touch");
    Check(!string.IsNullOrWhiteSpace(label) && MobileControlsText.IsTouchName(label), $"Recognize the {locale} touch binding");
    var pointerLabel = MobileControlsText.Format(locale, "HideSystemMousePointer");
    Check(!string.IsNullOrWhiteSpace(pointerLabel) && pointerLabel != "HideSystemMousePointer"
        && (locale == "en-US" || pointerLabel != MobileControlsText.Format("en-US", "HideSystemMousePointer")),
        $"Localize the system pointer setting in {locale}");
    var message = MobileControlsText.Format(locale, "TextureMissingFile", "sample.png");
    Check(message.Contains("sample.png") && (locale == "en-US" || message != MobileControlsText.Format("en-US", "TextureMissingFile", "sample.png")),
        $"Format texture diagnostics in {locale}");
}

Check(!MobileTouchInput.SelectHardware(false, false), "A virtual key or wheel cannot activate hardware input");
Check(!MobileTouchInput.SelectHardware(true, true), "Keep the touch owner until its last release is delivered");
Check(MobileTouchInput.SelectHardware(true, false), "Hand off to the hardware mouse after the last contact");
Check(!MobileJoystickInput.PreferNativeInterface(false, false, true), "Virtual input keeps the touch UI");
Check(MobileJoystickInput.PreferNativeInterface(false, true, true), "Physical keyboard and mouse restore the native UI");
Check(!MobileJoystickInput.PreferNativeInterface(false, true, false), "Preserve the user's auto-hide opt-out");
Check(MobileJoystickInput.PreferNativeInterface(true, false, false)
    && MobileJoystickInput.PreferNativeInterface(true, true, true), "Gamepad navigation always uses the native UI");
var rawMouse = new MouseState(300, 400, 120, ButtonState.Pressed, default, default, default, ButtonState.Pressed);
var wheel = MobileMouseButtons.WithWheelOffset(rawMouse, 240);
Check(wheel.ScrollWheelValue == 360 && rawMouse.ScrollWheelValue == 120 && wheel.X == 300 && wheel.Y == 400
    && wheel.LeftButton == ButtonState.Pressed && wheel.XButton2 == ButtonState.Pressed,
    "Virtual scrolling affects only the published wheel counter");
Check(MobileMouseButtons.WithWheelOffset(wheel, -240) == rawMouse, "Virtual wheel offsets are reversible");

var oldProfile = JsonConvert.DeserializeObject<MobileJoystickConfig>(
    """{"EnableTouchInput":false,"EnableMouseFallback":true,"ShowMouseCursor":true,"LauncherActiveLayoutPack":"custom","EnablePinchZoom":false}""");
var savedProfile = JObject.FromObject(oldProfile);
Check(new[] { "EnableTouchInput", "EnableMouseFallback", "ShowMouseCursor" }.All(key => !savedProfile.ContainsKey(key)),
    "Retired input switches must not round-trip as extension data");
Check(!oldProfile.EnablePinchZoom && oldProfile.ActiveLayoutPackId == "custom", "Keep unrelated settings and launcher fields");
Check(oldProfile.HideSystemMousePointer, "Older profiles default to hiding the extra system pointer");
var optOut = JsonConvert.DeserializeObject<MobileJoystickConfig>("""{"HideSystemMousePointer":false}""");
Check(!JsonConvert.DeserializeObject<MobileJoystickConfig>(JsonConvert.SerializeObject(optOut)).HideSystemMousePointer,
    "Persist an explicit system pointer opt-out");
var actions = JsonConvert.DeserializeObject<MobileControlAction[]>("""[35,36,"TogglePointerMode",37,"ShowKeyboard",48]""");
Check(actions.SequenceEqual(new[] { MobileControlAction.MapAlphaCycle, MobileControlAction.Unbound, MobileControlAction.Unbound,
    MobileControlAction.PerformanceDisplay, MobileControlAction.ShowKeyboard, MobileControlAction.EditCurrentPage }),
    "Retired shortcuts become unbound without renumbering later actions");
Check(JsonConvert.SerializeObject(actions) == "[35,22,22,37,38,48]", "Continue saving numeric action IDs");

var plan = new ControlLayerPlan();
var craft = new ModUiTarget("MagicStorage", "MagicStorage: StorageAccess", "MagicStorage.UI.States.CraftingUIState");
var store = craft with { Window = "MagicStorage.UI.States.StorageUIState" };
var first = new ModUiTarget("OtherMod", "NONE", "OtherMod.RecipeWindow");
var second = new ModUiTarget("AnotherMod", "NONE", "AnotherMod.StatWindow");
var raw = new ModUiTarget("NoLayoutAdapter", "Custom panel");
var logic = new ModUiTarget("MagicStorage", "MagicStorage: UI Panel Logic");
plan.Observe(0, logic, includeInAll: false);
plan.Observe(4, craft);
plan.Observe(5, first);
plan.Observe(7, second);
plan.Observe(9, raw);
plan.Place("jump", new(true), false);
plan.Place("stick", new(false), false);
plan.Place("aim", new(false, first), false);
plan.Place("wheel", new(true, craft), false);
plan.Place("overlay", new(false, second), false);
plan.Place("unused", new(false, store), false);
plan.Place("raw", new(true, raw), false);
plan.Place("normal", null, false);
Check(plan.Gaps.SequenceEqual(new[] { 4, 5, 7, 10 }), "Only distinct gaps create passes");
Check(plan.GapFor("stick") == 4 && plan.GapFor("jump") == 10, "Global placement skips early bookkeeping");
Check(plan.GapFor("wheel") == plan.GapFor("aim"), "Adjacent windows share the same pass");
Check(plan.OrderFor("wheel", 100) == 6 && plan.OrderFor("overlay", 100) == 9, "Touch order includes previous inserted passes");
Check(plan.OrderFor("raw", 100) == 13, "A mod without an editor adapter is individually selectable");
Check(plan.GapFor("normal") == -1 && plan.GapFor(null) == -1, "Legacy controls retain the default pass");
Check(plan.GapFor("unused") == -1, "Another window on the same layer is not a match");
Check(plan.GapFor("aim") != plan.GapFor("overlay"), "Same layer name in different mods");
plan.Clear();
plan.Observe(2, store);
plan.Place("wheel", new(true, craft), false);
plan.Place("upper", new(true), true);
Check(plan.Gaps.Count == 0 && plan.OrderFor("wheel", 99) == 99, "Closed target falls back and final HUD is not duplicated");
plan.Clear();
plan.Observe(12, craft);
plan.Place("wheel", new(false, craft), true);
Check(plan.GapFor("wheel") == 12, "Reopening follows the new layer order");
plan.Clear();
plan.Place("stick", new(false), true);
Check(plan.GapFor("stick") == -1, "Missing mods leave the HUD usable");

var original = new MobileCustomPreset { Name = "Test", Controls = [
    new() { Id = "a", Kind = MobileCustomControlKind.Button, Action = MobileControlAction.Heal, ShowInInventory = true },
    new() { Id = "b", Kind = MobileCustomControlKind.Joystick, ShowInInventory = false, ModUiLayer = new(true) }
] };
var history = new MobileControlEditorHistory(original);
original.Controls[0].ModUiLayer = new(false, craft);
history.Record(original);
Check(history.Undo().Controls[0].ModUiLayer == null, "Undo restores the original layer");
Check(history.Redo().Controls[0].ModUiLayer == new ModUiLayerPreference(false, craft), "Redo restores a window");
var loaded = JsonConvert.DeserializeObject<MobileCustomPreset>(JsonConvert.SerializeObject(history.Current));
MobileCustomControls.Validate(loaded);
Check(loaded.Controls[0].ModUiLayer == new ModUiLayerPreference(false, craft), "Window choice survives save and validation");
Check(loaded.Controls[1].ModUiLayer == new ModUiLayerPreference(true) && loaded.Controls[1].ShowInInventory == false,
    "Visibility is independent of global order");
Check(!JsonConvert.SerializeObject(new MobileCustomControl()).Contains("ModUiLayer"), "Old layouts need no migration");
loaded.Controls[0].ModUiLayer = new(false, new ModUiTarget("Missing", " "));
MobileCustomControls.Validate(loaded);
Check(loaded.Controls[0].ModUiLayer == null, "An invalid target cannot silently become a global rule");

var interfaceEditor = new MobileInterfaceLayoutEditor();
var sourceControls = new MobileCustomPreset { Controls = [new() { Id = "interface-control", Kind = MobileCustomControlKind.Button }] };
interfaceEditor.Open(new MobileInterfaceLayoutProfile(), sourceControls);
interfaceEditor.Control("interface-control").ModUiLayer = new(true);
Check(sourceControls.Controls[0].ModUiLayer == null, "Interface editing keeps control changes in a draft");
var simple = new MobileJoystickConfig { ControlLayout = MobileControlLayoutMode.Simple };
try {
    interfaceEditor.Save(simple, () => throw new IOException("Simulated write failure"));
    throw new InvalidOperationException("Expected the save failure to propagate");
}
catch (IOException) {
    Check(simple.InterfaceOverride == null && simple.EditedSimple == null, "Failed writes restore the original automatic layout");
}
interfaceEditor.Save(simple, () => { });
Check(simple.EditedSimple.Controls[0].ModUiLayer == new ModUiLayerPreference(true),
    "Interface editor applies the layer to the selected layout");
interfaceEditor.SetControlLayer("interface-control", null);
interfaceEditor.Undo();
Check(interfaceEditor.Control("interface-control").ModUiLayer == new ModUiLayerPreference(true),
    "Interface editor undo restores a control draft");
interfaceEditor.Redo();
Check(interfaceEditor.Control("interface-control").ModUiLayer == null,
    "Interface editor redo restores the newer control draft");
var automatic = new MobileJoystickConfig { ControlLayout = MobileControlLayoutMode.Advanced };
interfaceEditor.Save(automatic, () => { });
Check(automatic.EditedAdvanced == null, "A HUD-only change preserves automatic button positions");
var otherSlot = new MobileCustomPreset { Name = "Other" };
var customConfig = new MobileJoystickConfig { ControlLayout = MobileControlLayoutMode.Custom,
    ActiveCustomPresetIndex = 1, CustomPresets = [otherSlot, sourceControls] };
interfaceEditor.BeginGesture();
interfaceEditor.Control("interface-control").X = .75f;
interfaceEditor.Save(customConfig, () => { });
Check(customConfig.CustomPresets.Count == 2 && ReferenceEquals(otherSlot, customConfig.CustomPresets[0])
    && customConfig.CustomPresets[1].Controls[0].X == .75f && sourceControls.Controls[0].X != .75f,
    "Moving a control replaces only the active custom slot");
interfaceEditor.Undo();
Check(interfaceEditor.Control("interface-control").X == sourceControls.Controls[0].X, "Undo restores the original button position");
interfaceEditor.Close();

// Directly painted controls need hit geometry even without a saved UI transform.
var layer = new MobileSpriteLayerLayout.LayerState("NoLayoutAdapter", "Custom panel");
layer.Start(null, InterfaceScaleType.UI, controlsOnly: true);
VertexPositionColorTexture Vertex(float x, float y) => new(new Vector3(x, y, 0), Color.White, Vector2.Zero);
VertexPositionColorTexture[] quads = [
    Vertex(10, 10), Vertex(20, 10), Vertex(10, 20), Vertex(20, 20),
    Vertex(40, 10), Vertex(50, 10), Vertex(40, 20), Vertex(50, 20)
];
layer.Submit(quads, Matrix.CreateScale(2), new Rectangle(0, 0, 120, 80));
Check(layer.HitSprite(new Vector2(30, 30)) && layer.HitSprite(new Vector2(90, 30)), "Scaled mod sprites receive the press");
Check(!layer.HitSprite(new Vector2(60, 30)), "The gap between two sprites stays touchable");
Check(quads[0].Position.X == 10 && !layer.DrewPlaced, "Hit observation does not move the mod");
layer.Skip();
Check(!layer.HitSprite(new Vector2(30, 30)), "Native panel hit testing supersedes sprite measurement");

// Filtering and navigation operate on a snapshot, never on the live control.
ControlLayerPicker.WindowRow[] entries = [
    new(craft, LocaleFixtures.Get("CraftWindow"), LocaleFixtures.Get("MagicStorage"), true),
    new(store, LocaleFixtures.Get("StorageWindow"), LocaleFixtures.Get("MagicStorage"), true),
    new(raw, "Custom panel", LocaleFixtures.Get("Standalone"), false),
    .. Enumerable.Range(0, 12).Select(i => new ControlLayerPicker.WindowRow(
        new($"Other{i:D2}", $"Overlay {i}"), "Overlay", $"Example {i:D2}", false)),
    .. Enumerable.Range(0, 13).Select(i => new ControlLayerPicker.WindowRow(
        new("Paged", $"Layer {i:D2}"), $"Page {i:D2}", "ZZZ", false))
];
var savedTarget = entries[^1].Target;
var owner = new MobileCustomControl { ModUiLayer = new(true, savedTarget), Name = "Jump" };
var picker = new ControlLayerPicker(entries, owner.ModUiLayer);
Check(picker.Filter == "Paged" && picker.WindowPage == 2 &&
    picker.Mods.Skip(picker.ModPage * ControlLayerPicker.Rows).Take(ControlLayerPicker.Rows).Any(m => m.Id == "Paged"),
    "Reopening locates the saved mod and window on both pages");
picker.TurnPage(true, -10);
Check(picker.ModPage == 0 && picker.WindowPage == 2, "Columns page independently");
picker.TurnPage(false, 20);
Check(picker.WindowPage == 2, "Last window page is bounded");
picker.Search("  MAGICstorage ");
Check(picker.Mods.Length == 1 && picker.Mods[0].Count == 2 && picker.Filter == null && picker.WindowPage == 0,
    "Searching internal IDs clears the prior filter and page");
picker.Search(LocaleFixtures.Get("Magic"));
Check(picker.Windows.Length == 2, "Localised mod names can be searched");
picker.Search(LocaleFixtures.Get("Craft"));
Check(picker.Windows.Single().Target == craft, "Localised window names can be searched");
picker.Search("craftingUISTATE");
Check(picker.Windows.Single().Target == craft, "Window class names can be searched");
picker.Search("storageaccess");
Check(picker.Windows.Length == 2, "Internal layer keys can be searched");
picker.Search("NoLayoutAdapter");
Check(picker.Windows.Single().Target == raw, "Sprite-only layers remain selectable without an adapter");
picker.SelectWindow(raw);
Check(picker.Draft == new ModUiLayerPreference(true, raw), "Changing the target keeps its direction");
picker.Search("no such result");
Check(picker.MatchCount == 0 && picker.Pages(true) == 1 && picker.Pages(false) == 1 &&
    picker.Draft.Target == raw, "Empty search retains the draft without invalid pages");
picker.Search("");
Check(picker.MatchCount == entries.Length && picker.Windows[0].Observed && picker.Windows[1].Observed,
    "Clearing search restores the complete list, observed windows first");
picker.SelectMod("MagicStorage");
Check(picker.Windows.Length == 2 && picker.Mods.Length == 15, "Selecting a mod narrows only the windows column");
picker.Choose(null);
Check(owner.ModUiLayer == new ModUiLayerPreference(true, savedTarget) && owner.Name == "Jump",
    "Dismissing the picker discards all edits and preserves the button name");
picker = new ControlLayerPicker([], null);
picker.SelectWindow(craft);
Check(picker.Draft == new ModUiLayerPreference(false, craft), "Selecting the window itself initially puts the control below it");
picker.Choose(new(false));
interfaceEditor.Open(new MobileInterfaceLayoutProfile(), sourceControls);
Check(interfaceEditor.SetControlLayer("interface-control", picker.Draft) && !interfaceEditor.SetControlLayer("interface-control", picker.Draft)
    && interfaceEditor.Control("interface-control").ModUiLayer == new ModUiLayerPreference(false),
    "Global choices work without any windows and applying twice does not duplicate history");
picker.Choose(null);
Check(interfaceEditor.SetControlLayer("interface-control", picker.Draft)
    && interfaceEditor.Control("interface-control").ModUiLayer == null, "Default clears the custom override");
interfaceEditor.Close();

foreach (var (width, height, split) in new[] { (2400, 1080, true), (1280, 720, true), (854, 480, true),
    (640, 360, true), (1024, 768, false), (540, 960, false), (360, 640, false) })
{
    var box = new ControlLayerPickerLayout(width, height, .9f);
    var screen = new Rectangle(0, 0, width, height);
    var mods = box.List(true);
    var windows = box.List(false);
    Check(box.Split == split && screen.Contains(box.Panel) && box.Panel.Contains(mods) && box.Panel.Contains(windows),
        $"On-screen picker at {width}x{height}");
    Check(split ? !mods.Intersects(windows) : mods == windows, $"Correct list mode at {width}x{height}");
    Check(windows.Bottom <= box.At(14, 431, 84, 42).Top && box.Panel.Contains(box.At(box.Width - 144, 488, 130, 46)),
        $"Pager and Apply fit below the list at {width}x{height}");
}
void CheckRows(MobileCustomControl control, MobileControlAction? device, bool modName, int inventoryY, int bindingHeight)
{
    var rows = new ControlPropertyLayout(control, device, modName);
    Check(rows.InventoryY == inventoryY &&
        rows.BindingY >= rows.InventoryY + 48 && rows.DeleteY >= rows.BindingY + bindingHeight &&
        ControlPropertyLayout.Header + rows.DeleteY + 42 <= rows.Height - 56,
        $"Property rows fit for {control.Kind}, {device}, name={modName}");
}
var button = new MobileCustomControl { Kind = MobileCustomControlKind.Button };
CheckRows(button, null, false, 58, 42);
CheckRows(button, null, true, 154, 42);
CheckRows(button, MobileControlAction.MousePanel, false, 250, 42);
CheckRows(button, MobileControlAction.KeyboardPanel, false, 202, 42);
CheckRows(new() { Kind = MobileCustomControlKind.Joystick }, null, false, 58, 42);
CheckRows(new() { Kind = MobileCustomControlKind.RadialMenu }, null, false, 106, 168);
CheckRows(new() { Kind = MobileCustomControlKind.Touchpad, Launcher = new() { Data = new JObject { ["type"] = "touchpad" } } },
    null, false, 58, 0);
var bounds = new Rectangle(8, 8, 1424, 704);
var toolbar = new Rectangle(350, 12, 740, 240);
foreach (var ctrl in new[] { new Rectangle(98, 48, 168, 168), new Rectangle(1170, 110, 150, 150) })
{
    var panel = ControlPropertyLayout.Place(bounds, ctrl, toolbar, 440, 370);
    Check(bounds.Contains(panel) && !panel.Intersects(ctrl) && !panel.Intersects(toolbar),
        "The auto-positioned property panel avoids the selected control and toolbar");
}
var tiny = new Rectangle(4, 4, 352, 632);
Check(tiny.Contains(ControlPropertyLayout.Place(tiny, new(95, 275, 180, 180), new(4, 4, 350, 180), 352, 448)),
    "The property panel stays within the screen even when overlap is unavoidable");

var hud = new MobileJoystickConfig();
Check(hud.HotbarMode.Orientation == MobileHotbarOrientation.Vertical && hud.HotbarMode.Region == MobileInterfaceRegion.Hotbar,
    "Classic packs use their existing hotbar by default");
var hotbarProfile = new MobileInterfaceLayoutProfile();
hotbarProfile.Set(MobileInterfaceRegion.Hotbar, new() { CenterX = .51f, CenterY = .2f, Scale = .7f });
hud.HotbarOrientation = MobileHotbarOrientation.Horizontal;
Check(hud.HotbarMode.Orientation == MobileHotbarOrientation.Horizontal && hud.HotbarMode.Placement(hotbarProfile).CenterX == .51f,
    "Follow layout respects the pack orientation and position");
foreach (var style in new[] { MobileHotbarStyle.Vertical, MobileHotbarStyle.Horizontal }) {
    hud.HotbarStyle = style;
    var mode = hud.HotbarMode;
    Check((mode.Orientation == MobileHotbarOrientation.Vertical) == (style == MobileHotbarStyle.Vertical)
        && mode.Placement(hotbarProfile) == null, $"Independent geometry for {style}");
    hotbarProfile.Set(mode.Region, new() { CenterX = .3f, CenterY = .3f * (int)style, Scale = .8f });
}
var savedBar = JsonConvert.DeserializeObject<MobileJoystickConfig>(JsonConvert.SerializeObject(hud));
Check(savedBar.HotbarStyle == MobileHotbarStyle.Horizontal && savedBar.HotbarOrientation == MobileHotbarOrientation.Horizontal,
    "Saving a hotbar override preserves the pack orientation");
var clonedBar = hotbarProfile.Clone();
clonedBar.Validate();
foreach (var style in Enum.GetValues<MobileHotbarStyle>()) {
    hud.HotbarStyle = style;
    Check(hud.HotbarMode.Placement(clonedBar)?.CenterY == (style == MobileHotbarStyle.FollowLayout ? .2f : .3f * (int)style),
        $"Edits stay separate when switching back to {style}");
}

var assembly = typeof(MobileCustomControl).Assembly;
foreach (var name in assembly.GetManifestResourceNames().Where(n => n.EndsWith(".hjson")))
{
    using var reader = new StreamReader(assembly.GetManifestResourceStream(name));
    var ui = JObject.Parse(Hjson.HjsonValue.Parse(reader.ReadToEnd()).ToString())["UI"];
    string[] required = ["VanillaUI", "ModUiLayer", "ModLayerBelow", "ModLayerFilter", "ModLayerSearch", "ModLayerDefaultHint",
        "ModLayerWindows", "ModLayerNoMatches", "ModLayerAllAbove", "ModLayerAllBelow", "Apply", "Cancel", "Close",
        "HealthAndManaStyle", "HotbarOrientation", "HotbarVertical", "HotbarHorizontal", "NativeMinimapBorder", "FollowLayout"];
    Check(required.All(key => !string.IsNullOrWhiteSpace((string)ui[key])), name);
}
Console.WriteLine($"PASS: {checks} control layer, preset and localization checks");
