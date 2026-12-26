using System;
using System.Collections;
using System.Collections.Generic;
using System.Linq;
using System.Reflection;
using Godot;
using HarmonyLib;

namespace STS2DualScreen;

internal enum DetailClose
{
    Fade,
    Now,
}

// A card's detail on the lower screen: tap a card in a pile or the deck.
//
//   pile grid --HolderPressed--> Open --> a second NInspectCardScreen, over
//   the pages: big card, arrows through the pile, "view upgrades", tips
//
// The game's own instance belongs to the top screen. Its Open and Close also
// take the controller (a blocking screen, B and A bindings), refocus the top
// screen and clear its tips. This copy is opened and closed here instead, so
// the top screen never notices.
internal static class DsCardDetail
{
    private const string InspectType = "MegaCrit.Sts2.Core.Nodes.Screens.NInspectCardScreen";
    private const string ButtonType = "MegaCrit.Sts2.Core.Nodes.GodotExtensions.NButton";
    private const string GridType = "MegaCrit.Sts2.Core.Nodes.Cards.NCardGrid";
    private const string HolderType = "MegaCrit.Sts2.Core.Nodes.Cards.Holders.NCardHolder";
    private const string TipSetType = "MegaCrit.Sts2.Core.Nodes.HoverTips.NHoverTipSet";
    private const string HolderPressed = "HolderPressed";

    /// <summary>Tips beside the big card, scaled up to what fits between it and the edge.</summary>
    public const float TipScale = 1.2f;

    // The game's sizes: the card pops from the first to the second.
    private const float CardStartScale = 1.75f;
    private const float CardScale = 2f;
    private const float BackstopAlpha = 0.9f;
    // "View upgrades" is made for a mouse; larger for a finger.
    private const float UpgradeScale = 1.4f;
    private const double OpenSeconds = 0.25;
    private const double CloseSeconds = 0.15;

    private static MethodInfo _create, _setCard, _enable, _disable, _dropHotkeys, _removeTip;
    private static FieldInfo _cards, _card, _backstop, _left, _right, _upgrade, _hotkeyIcon;
    private static FieldInfo _gridCards, _activeTips;
    private static PropertyInfo _holderModel;
    private static bool _ready;

    private static Control _screen;
    private static Tween _tween;
    private static Control _resizeHooked;
    private static bool _updating;

    /// <summary>A card's detail covers the pages.</summary>
    public static bool Shown { get; private set; }

    public static void Apply(Harmony harmony)
    {
        try
        {
            if (!Resolve())
            {
                DsLog.Warn("card detail: game members not found; cards on the lower screen don't open");
                return;
            }

            Patch(harmony, InspectType, "Close", prefix: nameof(ClosePrefix));
            Patch(harmony, InspectType, "UpdateCardDisplay", prefix: nameof(UpdatePrefix), finalizer: nameof(UpdateFinalizer));
            Patch(harmony, TipSetType, "Clear", prefix: nameof(ClearTipsPrefix));
            _ready = true;
        }
        catch (Exception e)
        {
            DsLog.Warn($"card detail: patch failed: {e.Message}");
        }
    }

    /// <summary>Taps on this pile grid's cards open their detail.</summary>
    public static void Watch(Control grid)
    {
        if (_ready)
        {
            grid.Connect(HolderPressed, Callable.From<Node>(holder => Open(grid, holder)));
        }
    }

    public static bool Owns(Control owner) => owner != null && ReferenceEquals(owner, _screen);

    public static void Close(DetailClose how)
    {
        if (!Shown)
        {
            return;
        }

        Shown = false;
        DsStyle.Kill(ref _tween);
        if (!GodotObject.IsInstanceValid(_screen))
        {
            return;
        }

        try
        {
            _screen.MouseFilter = Control.MouseFilterEnum.Ignore;
            SetButtons(_disable);
            ClearTips();
        }
        catch (Exception e)
        {
            DsLog.Warn($"card detail: could not close cleanly: {e.InnerException?.Message ?? e.Message}");
        }

        if (how == DetailClose.Now)
        {
            _screen.Visible = false;
            return;
        }

        var screen = _screen;
        _tween = DsStyle.Animate(screen, CloseSeconds);
        _tween.TweenProperty(screen, DsNodePaths.ModulateA, 0f, CloseSeconds);
        _tween.TweenCallback(Callable.From(() => screen.Visible = false));
        ParkPointer();
        DsGameHooks.OnDetailClosed();
    }

    /// <summary>Frees the copy, and the cards it holds; the next tap makes a new one.</summary>
    public static void Drop()
    {
        Close(DetailClose.Now);
        if (GodotObject.IsInstanceValid(_screen))
        {
            _screen.QueueFree();
        }
        _screen = null;
    }

    // ── opening ────────────────────────────────────────────────────────────

    private static void Open(Control grid, Node holder)
    {
        if (Shown || DsBottomScreen.Instance is not { } bottom)
        {
            return;
        }

        try
        {
            // A copy: the pile may change while its card is up.
            var cards = (IList)Activator.CreateInstance(_cards.FieldType, _gridCards.GetValue(grid));
            var index = cards.IndexOf(_holderModel.GetValue(holder));
            if (index < 0 || !EnsureScreen(bottom))
            {
                return;
            }

            Shown = true;
            DsStyle.Kill(ref _tween);
            _screen.Visible = true;
            _screen.MouseFilter = Control.MouseFilterEnum.Stop;
            _cards.SetValue(_screen, cards);
            _setCard.Invoke(_screen, new object[] { index });
            SetButtons(_enable);
            // Enabled, "view upgrades" binds the controller's confirm button.
            _dropHotkeys.Invoke(_upgrade.GetValue(_screen), null);
            AnimateIn();
            ParkPointer();
        }
        catch (Exception e)
        {
            DsLog.Warn($"card detail: could not open: {e.InnerException?.Message ?? e.Message}");
            Drop();
        }
    }

    private static bool EnsureScreen(DsBottomScreen bottom)
    {
        if (GodotObject.IsInstanceValid(_screen))
        {
            return true;
        }

        if (_create.Invoke(null, null) is not Control screen)
        {
            return false;
        }

        // Hidden as it enters the tree: visible, its _Ready plays a close.
        var layer = bottom.DetailLayer;
        _screen = screen;
        screen.Name = "DsCardDetail";
        screen.Visible = false;
        layer.AddChild(screen);

        ((CanvasItem)_backstop.GetValue(screen)).Modulate = Colors.Black with { A = BackstopAlpha };
        var upgrade = (Control)_upgrade.GetValue(screen);
        upgrade.Scale = Vector2.One * UpgradeScale;
        HideHotkey(upgrade);

        // It notes its layout once, in _Ready.
        if (!ReferenceEquals(_resizeHooked, layer))
        {
            _resizeHooked = layer;
            layer.Resized += Drop;
        }
        return true;
    }

    // Touch only: no controller icon, even as the top screen changes modes.
    private static void HideHotkey(Control upgrade)
    {
        if (_hotkeyIcon?.GetValue(upgrade) is not CanvasItem icon)
        {
            return;
        }

        icon.Visible = false;
        _hotkeyIcon.SetValue(upgrade, null);
    }

    private static void AnimateIn()
    {
        var card = (Control)_card.GetValue(_screen);
        card.Scale = Vector2.One * CardStartScale;
        _screen.Modulate = Colors.White with { A = 0f };

        _tween = DsStyle.Animate(_screen, OpenSeconds).SetParallel(true);
        _tween.TweenProperty(_screen, DsNodePaths.ModulateA, 1f, OpenSeconds).SetEase(Tween.EaseType.Out).SetTrans(Tween.TransitionType.Expo);
        _tween.TweenProperty(card, DsNodePaths.Scale, Vector2.One * CardScale, OpenSeconds).SetEase(Tween.EaseType.Out).SetTrans(Tween.TransitionType.Back);
    }

    private static void SetButtons(MethodInfo state)
    {
        foreach (var button in new[] { _left, _right, _upgrade })
        {
            state.Invoke(button.GetValue(_screen), null);
        }
    }

    // The touch that opened or closed it leaves the pointer over a card,
    // which would stay (or become) hovered. After the event being handled.
    private static void ParkPointer() =>
        Callable.From(() => DsBottomScreen.Instance?.ParkPointer()).CallDeferred();

    // ── the game's side ────────────────────────────────────────────────────

    private static bool ClosePrefix(object __instance)
    {
        if (!ReferenceEquals(__instance, _screen))
        {
            return true;
        }

        Close(DetailClose.Fade);
        return false;
    }

    private static void UpdatePrefix(object __instance) => _updating = ReferenceEquals(__instance, _screen);

    private static void UpdateFinalizer() => _updating = false;

    // Showing a card clears every tip in the game; the copy clears only the lower screen's.
    private static bool ClearTipsPrefix()
    {
        if (!_updating)
        {
            return true;
        }

        ClearTips();
        return false;
    }

    private static void ClearTips()
    {
        if (DsBottomScreen.Instance is not { } bottom || _activeTips.GetValue(null) is not IDictionary tips)
        {
            return;
        }

        foreach (var owner in tips.Keys.Cast<Control>().Where(bottom.IsBottom).ToList())
        {
            _removeTip.Invoke(null, new object[] { owner });
        }
    }

    // ── lookup ─────────────────────────────────────────────────────────────

    private static bool Resolve()
    {
        var inspect = AccessTools.TypeByName(InspectType);
        var button = AccessTools.TypeByName(ButtonType);
        var grid = AccessTools.TypeByName(GridType);
        var holder = AccessTools.TypeByName(HolderType);
        var tips = AccessTools.TypeByName(TipSetType);
        if (inspect == null || button == null || grid == null || holder == null || tips == null)
        {
            return false;
        }

        _create = AccessTools.Method(inspect, "Create");
        _setCard = AccessTools.Method(inspect, "SetCard");
        _cards = AccessTools.Field(inspect, "_cards");
        _card = AccessTools.Field(inspect, "_card");
        _backstop = AccessTools.Field(inspect, "_backstop");
        _left = AccessTools.Field(inspect, "_leftButton");
        _right = AccessTools.Field(inspect, "_rightButton");
        _upgrade = AccessTools.Field(inspect, "_upgradeTickbox");

        _enable = AccessTools.Method(button, "Enable");
        _disable = AccessTools.Method(button, "Disable");
        _dropHotkeys = AccessTools.Method(button, "UnregisterHotkeys");
        // Cosmetic: may be missing.
        _hotkeyIcon = AccessTools.Field(button, "_hotkeyIcon");

        _gridCards = AccessTools.Field(grid, "_cards");
        _holderModel = AccessTools.Property(holder, "CardModel");
        _removeTip = AccessTools.Method(tips, "Remove");
        _activeTips = AccessTools.Field(tips, "_activeHoverTips");

        var members = new List<MemberInfo>
        {
            _create, _setCard, _cards, _card, _backstop, _left, _right, _upgrade,
            _enable, _disable, _dropHotkeys, _gridCards, _holderModel, _removeTip, _activeTips,
        };
        return !members.Contains(null);
    }

    private static void Patch(Harmony harmony, string type, string method, string prefix, string finalizer = null)
    {
        var target = AccessTools.Method(AccessTools.TypeByName(type), method)
            ?? throw new MissingMethodException(type, method);
        harmony.Patch(
            target,
            prefix: new HarmonyMethod(typeof(DsCardDetail), prefix),
            finalizer: finalizer == null ? null : new HarmonyMethod(typeof(DsCardDetail), finalizer));
    }
}
