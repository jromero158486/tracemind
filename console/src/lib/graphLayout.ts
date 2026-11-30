export interface LayoutNode {
  id: string;
  layer: number;
  x: number;
  y: number;
}

export interface Layout {
  nodes: Map<string, LayoutNode>;
  width: number;
  height: number;
}

export const NODE_W = 172;
export const NODE_H = 64;
const COL_GAP = 190;
const ROW_GAP = 36;
const PAD = 16;
const BOTTOM = 56; // room for edges that skip a layer and their labels

/**
 * Deterministic layered layout: each node sits one column right of its deepest caller (longest path from a
 * root), so request flow reads left to right. Cycles are tolerated by capping the layer at the node count.
 */
export function layeredLayout(ids: readonly string[], edges: readonly { source: string; target: string }[]): Layout {
  const nodes = [...new Set(ids)].sort();
  const layer = new Map<string, number>(nodes.map((n) => [n, 0]));
  for (let pass = 0; pass < nodes.length; pass++) {
    let changed = false;
    for (const e of edges) {
      if (e.source === e.target || !layer.has(e.source) || !layer.has(e.target)) continue;
      const next = Math.min((layer.get(e.source) ?? 0) + 1, nodes.length - 1);
      if (next > (layer.get(e.target) ?? 0)) {
        layer.set(e.target, next);
        changed = true;
      }
    }
    if (!changed) break;
  }
  const columns = new Map<number, string[]>();
  for (const n of nodes) {
    const l = layer.get(n) ?? 0;
    columns.set(l, [...(columns.get(l) ?? []), n]);
  }
  const tallest = Math.max(1, ...[...columns.values()].map((c) => c.length));
  const height = PAD * 2 + BOTTOM + tallest * NODE_H + (tallest - 1) * ROW_GAP;
  const layers = Math.max(1, columns.size === 0 ? 1 : Math.max(...columns.keys()) + 1);
  const width = PAD * 2 + layers * NODE_W + (layers - 1) * COL_GAP;
  const out = new Map<string, LayoutNode>();
  for (const [l, members] of columns) {
    const columnHeight = members.length * NODE_H + (members.length - 1) * ROW_GAP;
    const top = (height - BOTTOM - columnHeight) / 2;
    members.forEach((id, i) => {
      out.set(id, { id, layer: l, x: PAD + l * (NODE_W + COL_GAP), y: top + i * (NODE_H + ROW_GAP) });
    });
  }
  return { nodes: out, width, height };
}
