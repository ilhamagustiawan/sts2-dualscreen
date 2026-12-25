using System;
using System.Collections.Generic;
using Godot;

namespace STS2DualScreen;

// The dock is visible before the first combat UI exists. Read the same Icon
// textures as its buttons without constructing a room or running game scripts.
internal static class DsPileIcons
{
    private const string CombatScene = "res://scenes/rooms/combat_room.tscn";

    public static void Load(DsDock dock)
    {
        try
        {
            foreach (var tab in new[] { "draw", "exhaust" })
            {
                if (dock.IconOf(tab) != null)
                    continue;
                var path = $"res://images/packed/combat_ui/{tab}_pile.png";
                if (ResourceLoader.Exists(path))
                    dock.SetIcon(tab, DsStyle.Icon(path));
            }

            if (dock.IconOf("draw") != null && dock.IconOf("exhaust") != null)
                return;
            if (!ResourceLoader.Exists(CombatScene))
                return;
            var scene = ResourceLoader.Load<PackedScene>(CombatScene);
            if (scene == null)
                return;
            var (draw, exhaust) = Read(scene);
            if (dock.IconOf("draw") == null) dock.SetIcon("draw", draw);
            if (dock.IconOf("exhaust") == null) dock.SetIcon("exhaust", exhaust);
        }
        catch (Exception e)
        {
            // Live buttons still supply the icons when combat starts.
            DsLog.Warn($"Could not preload combat pile icons: {e.Message}");
        }
    }

    internal static (Texture2D Draw, Texture2D Exhaust) Read(PackedScene room)
    {
        Texture2D draw = null, exhaust = null;
        // A shared button scene can be instanced under both pile names.
        var visited = new HashSet<(ulong, string)>();
        void Scan(PackedScene scene, string root)
        {
            if (!visited.Add((scene.GetInstanceId(), root)))
                return;
            var state = scene.GetState();
            // Overrides in the outer scene take precedence over a nested
            // button's default texture. Look for them before descending.
            var count = state.GetNodeCount();
            for (var i = 1; i < count && (draw == null || exhaust == null); i++)
            {
                if (state.GetNodeName(i) != "Icon")
                    continue;
                using var parent = state.GetNodePath(i, true);
                var pile = parent.GetNameCount() == 0 || parent.ToString() == "."
                    ? root : parent.GetName(parent.GetNameCount() - 1);
                if (pile == "DrawPile") draw ??= Texture(state, i);
                if (pile == "ExhaustPile") exhaust ??= Texture(state, i);
            }
            for (var i = 0; i < count && (draw == null || exhaust == null); i++)
            {
                if (state.GetNodeInstance(i) is not { } child)
                    continue;
                var name = state.GetNodeName(i).ToString();
                Scan(child, i == 0 ? root : name is "DrawPile" or "ExhaustPile" ? name : null);
            }
        }
        Scan(room, null);
        return (draw, exhaust);
    }

    private static Texture2D Texture(SceneState state, int index)
    {
        for (var p = 0; p < state.GetNodePropertyCount(index); p++)
        {
            if (state.GetNodePropertyName(index, p) != "texture")
                continue;
            using var value = state.GetNodePropertyValue(index, p);
            return value.As<Texture2D>();
        }
        // The Icon itself may be a scene instance with the texture on its root.
        return state.GetNodeInstance(index) is { } icon ? Texture(icon.GetState(), 0) : null;
    }
}
