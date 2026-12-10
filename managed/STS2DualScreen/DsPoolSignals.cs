using System;
using System.Collections.Generic;
using System.Linq;
using Godot;
using HarmonyLib;
using GodotDictionary = Godot.Collections.Dictionary;

namespace STS2DualScreen;

// The game's node pool, without its cost in garbage.
//
// A card (NCard) or grid card holder going back to the pool has every
// signal connection of its whole subtree cut first
// (NodePool<T>.DisconnectIncomingAndOutgoingSignals). For each node, the
// game asks for its full signal list, a dictionary per signal with argument
// arrays, some 30 for a Control, then for the connections of each signal.
// Cards go back by the dozen when a pile page's grid is rebuilt, as a turn
// starts:
//
//   turn start -> draw pile changes -> NCardGrid.InitGrid -> ~20 cards freed
//              -> thousands of dictionaries -> 2 GCs, a 200-300 ms frame
//
// Here the same connections are cut: the signal names are read once per
// node type, and only a signal that has connections (HasConnections) is
// asked for them.
internal static class DsPoolSignals
{
    private const string PoolType = "MegaCrit.Sts2.Core.Nodes.Pooling.NodePool`1";
    private const string CardType = "MegaCrit.Sts2.Core.Nodes.Cards.NCard";

    private static readonly Variant NameKey = Variant.CreateFrom("name");
    private static readonly Variant CallableKey = Variant.CreateFrom("callable");
    private static readonly Variant SignalKey = Variant.CreateFrom("signal");

    // Keyed by the node's C# type and its script: what its signal list depends on.
    private static readonly Dictionary<(Type, ulong), StringName[]> _signalNames = new();

    private static bool _warned;

    public static void Apply(Harmony harmony)
    {
        if (!DsEntry.Config.FastPoolSignals)
            return;

        // NodePool<T> shares its code among node types; patching one patches all.
        var pool = AccessTools.TypeByName(PoolType);
        var card = AccessTools.TypeByName(CardType);
        var disconnect = pool == null || card == null
            ? null
            : AccessTools.Method(pool.MakeGenericType(card), "DisconnectIncomingAndOutgoingSignals");
        if (disconnect == null)
        {
            DsLog.Warn("pool signals: NodePool.DisconnectIncomingAndOutgoingSignals not found; left as is");
            return;
        }
        try
        {
            harmony.Patch(disconnect, prefix: new HarmonyMethod(typeof(DsPoolSignals), nameof(DisconnectPrefix)));
        }
        catch (Exception e)
        {
            DsLog.Warn($"pool signals: could not patch the node pool: {e.Message}");
        }
    }

    // Should anything here fail, the game's own walk runs after it.
    private static bool DisconnectPrefix(Node obj)
    {
        try
        {
            Disconnect(obj);
            return false;
        }
        catch (Exception e)
        {
            if (!_warned)
            {
                _warned = true;
                DsLog.Warn($"pool signals: falling back to the game's walk: {e.Message}");
            }
            return true;
        }
    }

    private static void Disconnect(Node node)
    {
        // Outgoing: only signals that have connections.
        foreach (var name in SignalNames(node))
        {
            if (!node.HasConnections(name))
                continue;
            foreach (GodotDictionary connection in node.GetSignalConnectionList(name))
                DisconnectOne(connection);
        }

        // Incoming, then the children, as the game does.
        foreach (GodotDictionary connection in node.GetIncomingConnections())
            DisconnectOne(connection);
        for (var i = 0; i < node.GetChildCount(); i++)
            Disconnect(node.GetChild(i));
    }

    private static StringName[] SignalNames(Node node)
    {
        var script = node.GetScript().AsGodotObject();
        var key = (node.GetType(), script?.GetInstanceId() ?? 0);
        if (_signalNames.TryGetValue(key, out var names))
            return names;
        names = node.GetSignalList().Select(signal => signal[NameKey].AsStringName()).ToArray();
        _signalNames[key] = names;
        return names;
    }

    // The game's DisconnectSignal: the same checks before each disconnect.
    private static void DisconnectOne(GodotDictionary connection)
    {
        var callable = connection[CallableKey].AsCallable();
        var signal = connection[SignalKey].AsSignal();
        var target = callable.Target;
        if (target == null && callable.Method == null && callable.Delegate == null)
            return;
        if (target != null && !GodotObject.IsInstanceValid(target))
            return;

        var name = signal.Name;
        var targetNode = target as Node;
        if (targetNode != null && !targetNode.IsInsideTree())
            return;

        var owner = signal.Owner;
        if (!GodotObject.IsInstanceValid(owner))
            return;
        if (targetNode != null && targetNode.HasSignal(name) && targetNode.IsConnected(name, callable))
            targetNode.Disconnect(name, callable);
        else if (owner is Node ownerNode && ownerNode.HasSignal(name) && ownerNode.IsConnected(name, callable))
            ownerNode.Disconnect(name, callable);
    }
}
