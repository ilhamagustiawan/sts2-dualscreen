using System.Collections;
using System.Collections.Generic;

namespace STS2DualScreen;

// A list that knows how far a loop over it has come, for a loop that reports
// its progress nowhere (the compat pack's asset pass, DsDeferredPreload).
internal sealed class DsCountedPaths : IReadOnlyList<string>
{
    private readonly IReadOnlyList<string> _paths;

    public DsCountedPaths(IReadOnlyList<string> paths)
    {
        _paths = paths;
    }

    /// <summary>Items the latest loop has taken.</summary>
    public int Visited { get; private set; }

    public int Count => _paths.Count;

    public string this[int index] => _paths[index];

    public IEnumerator<string> GetEnumerator()
    {
        Visited = 0;
        foreach (var path in _paths)
        {
            Visited++;
            yield return path;
        }
    }

    IEnumerator IEnumerable.GetEnumerator() => GetEnumerator();
}
