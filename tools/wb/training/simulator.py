"""Score-free WB simulation, reference, shared linear features and bounded search."""
from dataclasses import dataclass
from functools import lru_cache
from itertools import product
from collections import deque
import re

FULL = (1 << 64) - 1
ROWS = tuple(255 << (8 * y) for y in range(8))
COLS = tuple(sum(1 << (8 * y + x) for y in range(8)) for x in range(8))
FEATURES = ("empty_cells", "mobility_permille", "largest_empty_rectangle",
            "open_3x3_windows", "isolated_empty_cells", "empty_components", "line_readiness")
DEFAULT_WEIGHTS = (12, 2, 9, 3, -20, -35, 1)
WINDOWS = tuple(sum(1 << (8 * (y + j) + x + i) for j in range(3) for i in range(3))
                for y in range(6) for x in range(6))


def from_hex(value):
    if not isinstance(value, str) or not re.fullmatch(r"[0-9a-f]{16}", value):
        raise ValueError("board must be a canonical lowercase hex16")
    return int(value, 16)


def to_hex(board):
    if type(board) is not int or not 0 <= board <= FULL:
        raise ValueError("invalid board")
    return f"{board:016x}"


@dataclass(frozen=True)
class Shape:
    mask: str
    width: int
    height: int
    cells: tuple


@lru_cache(maxsize=512)
def parse_shape(mask):
    """Validate observed orientation; no implicit normalization, reflection or creation."""
    if not isinstance(mask, str) or len(mask) > 71:
        raise ValueError("invalid mask")
    rows = mask.split("/")
    height, width = len(rows), len(rows[0])
    if not 1 <= width <= 8 or not 1 <= height <= 8 or any(
        len(r) != width or set(r) - {"0", "1"} for r in rows):
        raise ValueError("mask must be rectangular binary, at most 8x8")
    cells = frozenset((x, y) for y, r in enumerate(rows) for x, c in enumerate(r) if c == "1")
    if not cells or min(x for x, _ in cells) != 0 or max(x for x, _ in cells) != width - 1 or \
       min(y for _, y in cells) != 0 or max(y for _, y in cells) != height - 1:
        raise ValueError("untrimmed or empty mask")
    todo = [next(iter(cells))]
    connected = set(todo)
    while todo:
        x, y = todo.pop()
        for p in ((x-1,y), (x+1,y), (x,y-1), (x,y+1)):
            if p in cells and p not in connected:
                connected.add(p)
                todo.append(p)
    if connected != cells and mask not in ("01/10", "100/010/001", "001/010/100"):
        raise ValueError("disconnected mask")
    return Shape(mask, width, height, tuple(sorted(cells)))


@lru_cache(maxsize=512)
def anchors(mask):
    shape = parse_shape(mask)
    return tuple((x, y, sum(1 << (8 * (y + dy) + x + dx) for dx, dy in shape.cells))
                 for y in range(9 - shape.height) for x in range(9 - shape.width))


def apply_bits(board, bits):
    if board & bits or not bits or (board | bits) & ~FULL:
        raise ValueError("illegal placement")
    placed = board | bits
    rows = tuple(y for y, m in enumerate(ROWS) if placed & m == m)
    cols = tuple(x for x, m in enumerate(COLS) if placed & m == m)
    clear = 0
    for r in rows:
        clear |= ROWS[r]
    for c in cols:
        clear |= COLS[c]
    return placed & ~clear, rows, cols


def apply(board, mask, x, y):
    shape = parse_shape(mask)
    if type(x) is not int or type(y) is not int or x < 0 or y < 0 or \
       x + shape.width > 8 or y + shape.height > 8:
        raise ValueError("out of bounds")
    bits = sum(1 << (8 * (y + dy) + x + dx) for dx, dy in shape.cells)
    return apply_bits(board, bits)


def matrix_apply(board, mask, x, y):
    shape = parse_shape(mask)
    if type(x) is not int or type(y) is not int or x < 0 or y < 0 or \
       x + shape.width > 8 or y + shape.height > 8:
        raise ValueError("out of bounds")
    grid = [[bool(board & (1 << (8 * r + c))) for c in range(8)] for r in range(8)]
    for dx, dy in shape.cells:
        if grid[y + dy][x + dx]:
            raise ValueError("collision")
        grid[y + dy][x + dx] = True
    rows = tuple(r for r in range(8) if all(grid[r]))
    cols = tuple(c for c in range(8) if all(grid[r][c] for r in range(8)))
    after = sum(1 << (8*r+c) for r in range(8) for c in range(8)
                if grid[r][c] and r not in rows and c not in cols)
    return after, rows, cols


def legal_moves(board, mask):
    return ((x,y,bits) for x,y,bits in anchors(mask) if not board & bits)


def largest_empty_rectangle(board):
    heights = [0]*8
    best = 0
    for y in range(8):
        for x in range(8):
            heights[x] = heights[x]+1 if not board & (1 << (8*y+x)) else 0
        stack = []
        for x, h in enumerate(heights + [0]):
            start = x
            while stack and stack[-1][1] > h:
                start, old = stack.pop()
                best = max(best, old * (x-start))
            if not stack or stack[-1][1] < h:
                stack.append((start,h))
    return best


def adjacent(bits):
    return (((bits & ~COLS[0]) >> 1) | ((bits & ~COLS[7]) << 1) |
            (bits >> 8) | (bits << 8)) & FULL


class Policy:
    """Frozen registry and feature cache. No score. Cache size bounded."""
    def __init__(self, masks, weights=DEFAULT_WEIGHTS, beam=12):
        self.masks = tuple(sorted(set(masks)))
        if not self.masks or not 1 <= beam <= 512:
            raise ValueError("nonempty registry and beam 1..512 required")
        self.anchors = tuple(a[2] for m in self.masks for a in anchors(m))
        self.weights = validate_weights(weights)
        self.beam = beam
        self.features = lru_cache(maxsize=32768)(self._features)

    def _features(self, board):
        empty = FULL ^ board
        seen = empty
        components = 0
        while seen:
            region = seen & -seen
            while True:
                expanded = region | (adjacent(region) & seen)
                if expanded == region:
                    break
                region = expanded
            seen &= ~region
            components += 1
        readiness = sum((board&m).bit_count()**2 for m in ROWS+COLS)
        return (empty.bit_count(),
                1000 * sum(not board & m for m in self.anchors) // len(self.anchors),
                largest_empty_rectangle(board),
                sum(not board & m for m in WINDOWS),
                (empty & ~adjacent(empty)).bit_count(), components, readiness)

    def value(self, board):
        return sum(v*w for v,w in zip(self.features(board), self.weights))

    def plan(self, board, masks):
        """Bounded beam with distinct states; completion depth dominates value.
        Every legal anchor/order considered among surviving beam states, not an
        exhaustive optimality claim. Live Kotlin solver must be benchmarked separately.
        Returns (after, actions [(slot,x,y,rowcount,colcount)], remaining slots).
        """
        remaining = tuple(range(len(masks)))
        if not 1 <= len(masks) <= 3 or any(m not in self.masks for m in masks):
            raise ValueError("batch contains unknown or invalid masks")
        frontier = [(board, (), remaining)]
        best = frontier[0]
        for _ in remaining:
            states = {}
            for prior, actions, slots in frontier:
                seen_shapes = set()
                for slot in slots:
                    mask = masks[slot]
                    if mask in seen_shapes:
                        continue
                    seen_shapes.add(mask)
                    rest = tuple(i for i in slots if i != slot)
                    for x,y,bits in legal_moves(prior, mask):
                        after,rows,cols = apply_bits(prior,bits)
                        a = actions + ((slot,x,y,len(rows),len(cols)),)
                        key = after,rest
                        if key not in states or a < states[key]:
                            states[key] = a
            if not states:
                break
            order = sorted(((b,a,r) for (b,r),a in states.items()),
                           key=lambda q: (not (not q[2] and q[0] == 0),-self.value(q[0]),q[1],q[0]))
            frontier = order[:self.beam]
            best = frontier[0]
        return best


def validate_weights(weights):
    if isinstance(weights, dict):
        if set(weights) != set(FEATURES):
            raise ValueError("weight keys must exactly match feature schema")
        weights = tuple(weights[k] for k in FEATURES)
    if len(weights) != len(FEATURES) or any(type(w) is not int or abs(w) > 10000 for w in weights):
        raise ValueError("weights must be seven bounded integers")
    return tuple(weights)
