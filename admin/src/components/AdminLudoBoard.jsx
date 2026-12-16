import { TokenPin } from "./TokenPin";
import {
  colorHex,
  getCellMeta,
  resolveTokenCell,
  tokenProgressLabel,
} from "../utils/ludoBoard";

const COLORS = ["red", "green", "yellow", "blue"];
const FINISHED_PROGRESS = 56;

const NEST_CLASSES = {
  red: "left-0 top-0 bg-[#e53935]",
  green: "right-0 top-0 bg-[#43a047]",
  yellow: "right-0 bottom-0 bg-[#fbc02d]",
  blue: "left-0 bottom-0 bg-[#1e88e5]",
};

const SLOT_BG_CLASSES = {
  red: "bg-[#e53935]",
  green: "bg-[#43a047]",
  yellow: "bg-[#fbc02d]",
  blue: "bg-[#1e88e5]",
};

const HOUSE_SLOT_POSITIONS = [
  "left-[35%] top-[35%]",
  "left-[65%] top-[35%]",
  "left-[35%] top-[65%]",
  "left-[65%] top-[65%]",
];

const LANE_CELL_CLASSES = {
  red: "bg-[#e53935] shadow-[inset_0_0_0_1px_rgba(0,0,0,0.22)]",
  green: "bg-[#43a047] shadow-[inset_0_0_0_1px_rgba(0,0,0,0.22)]",
  yellow: "bg-[#fbc02d] shadow-[inset_0_0_0_1px_rgba(0,0,0,0.22)]",
  blue: "bg-[#1e88e5] shadow-[inset_0_0_0_1px_rgba(0,0,0,0.22)]",
};

const ARROW_ROTATE_CLASSES = {
  red: "rotate-90",
  green: "rotate-180",
  yellow: "-rotate-90",
  blue: "",
};

const STACK_POSITION_CLASSES = {
  2: ["left-[32%]", "left-[68%]"],
  3: ["left-[28%] top-[40%]", "left-1/2 top-[62%]", "left-[72%] top-[40%]"],
  4: [
    "left-[30%] top-[32%]",
    "left-[70%] top-[32%]",
    "left-[30%] top-[70%]",
    "left-[70%] top-[70%]",
  ],
};

const HOME_FINISH_ZONE = {
  red: { left: 44.5, top: 50 },
  green: { left: 50, top: 44.5 },
  yellow: { left: 55.5, top: 50 },
  blue: { left: 50, top: 55.5 },
};

const HOME_FINISH_LAYOUTS = {
  red: {
    1: [{ x: 0, y: 0 }],
    2: [
      { x: 0.3, y: -2.4 },
      { x: 0.3, y: 2.4 },
    ],
    3: [
      { x: -0.6, y: -2.5 },
      { x: -0.6, y: 2.5 },
      { x: 1.6, y: 0 },
    ],
    4: [
      { x: -0.8, y: -2.3 },
      { x: -0.8, y: 2.3 },
      { x: 1.7, y: -1.2 },
      { x: 1.7, y: 1.2 },
    ],
  },
  green: {
    1: [{ x: 0, y: 0 }],
    2: [
      { x: -2.4, y: 0.3 },
      { x: 2.4, y: 0.3 },
    ],
    3: [
      { x: -2.5, y: -0.6 },
      { x: 2.5, y: -0.6 },
      { x: 0, y: 1.6 },
    ],
    4: [
      { x: -2.3, y: -0.8 },
      { x: 2.3, y: -0.8 },
      { x: -1.2, y: 1.7 },
      { x: 1.2, y: 1.7 },
    ],
  },
  yellow: {
    1: [{ x: 0, y: 0 }],
    2: [
      { x: -0.3, y: -2.4 },
      { x: -0.3, y: 2.4 },
    ],
    3: [
      { x: 0.6, y: -2.5 },
      { x: 0.6, y: 2.5 },
      { x: -1.6, y: 0 },
    ],
    4: [
      { x: 0.8, y: -2.3 },
      { x: 0.8, y: 2.3 },
      { x: -1.7, y: -1.2 },
      { x: -1.7, y: 1.2 },
    ],
  },
  blue: {
    1: [{ x: 0, y: 0 }],
    2: [
      { x: -2.4, y: -0.3 },
      { x: 2.4, y: -0.3 },
    ],
    3: [
      { x: -2.5, y: 0.6 },
      { x: 2.5, y: 0.6 },
      { x: 0, y: -1.6 },
    ],
    4: [
      { x: -2.3, y: 0.8 },
      { x: 2.3, y: 0.8 },
      { x: -1.2, y: -1.7 },
      { x: 1.2, y: -1.7 },
    ],
  },
};

function getHomeFinishCenterPercent(color, finishSlot, finishCount) {
  const zone = HOME_FINISH_ZONE[color] ?? HOME_FINISH_ZONE.red;
  const count = Math.min(Math.max(finishCount || 1, 1), 4);
  const slot = Math.min(Math.max(finishSlot || 0, 0), count - 1);
  const layouts = HOME_FINISH_LAYOUTS[color] ?? HOME_FINISH_LAYOUTS.red;
  const fan = layouts[count][slot] ?? { x: 0, y: 0 };
  return {
    left: zone.left + fan.x,
    top: zone.top + fan.y,
  };
}

function buildBoardTokenState(players) {
  const yardTokenMap = {
    red: [null, null, null, null],
    green: [null, null, null, null],
    yellow: [null, null, null, null],
    blue: [null, null, null, null],
  };
  const boardEntries = new Map();
  const finishTokens = [];

  for (const player of players || []) {
    const color = String(player.color || "").toLowerCase();
    if (!COLORS.includes(color)) continue;
    const tokens = Array.isArray(player.tokens) ? player.tokens : [];

    tokens.forEach((progress, tokenIndex) => {
      const token = {
        id: `${player.userId}-${tokenIndex}`,
        color,
        tokenIndex,
        progress: Number(progress),
        playerName: player.displayName,
        isAbandoned: Boolean(player.isAbandoned),
      };

      if (token.progress < 0) {
        yardTokenMap[color][tokenIndex] = token;
        return;
      }

      if (token.progress >= FINISHED_PROGRESS) {
        finishTokens.push(token);
        return;
      }

      const cell = resolveTokenCell(color, token.progress, tokenIndex);
      if (!cell) return;
      const key = `${cell[0]}-${cell[1]}`;
      const list = boardEntries.get(key) || [];
      list.push(token);
      boardEntries.set(key, list);
    });
  }

  return { yardTokenMap, boardEntries, finishTokens };
}

function StarIcon() {
  return (
    <svg
      className="pointer-events-none absolute left-1/2 top-1/2 z-[1] h-[62%] w-[62%] -translate-x-1/2 -translate-y-1/2"
      viewBox="0 0 24 24"
      aria-hidden="true"
    >
      <path
        fill="none"
        stroke="#424242"
        strokeWidth="1.2"
        strokeLinejoin="round"
        d="M12 3.2l2.05 5.15 5.55.4-4.25 3.7 1.3 5.35L12 15.2l-4.65 2.6 1.3-5.35-4.25-3.7 5.55-.4z"
      />
    </svg>
  );
}

function ArrowIcon({ color }) {
  return (
    <svg
      className={`pointer-events-none absolute left-1/2 top-1/2 z-[1] h-[58%] w-[58%] -translate-x-1/2 -translate-y-1/2 ${ARROW_ROTATE_CLASSES[color] || ""}`}
      viewBox="0 0 24 24"
      aria-hidden="true"
    >
      <path fill={colorHex(color)} d="M12.75 20h-1.5v-9.5H8L12 4l4.001 6.5H12.75z" />
    </svg>
  );
}

function CenterDiamond() {
  return (
    <svg
      className="pointer-events-none absolute left-[40%] top-[40%] z-[3] h-[20%] w-[20%]"
      viewBox="0 0 30 30"
      aria-hidden="true"
    >
      <polygon points="15,15 0,0 30,0" fill="#43a047" />
      <polygon points="15,15 30,0 30,30" fill="#fbc02d" />
      <polygon points="15,15 30,30 0,30" fill="#1e88e5" />
      <polygon points="15,15 0,30 0,0" fill="#e53935" />
    </svg>
  );
}

function TokenMarker({ token, stackIndex = 0, stackCount = 1, inHouse = false, inFinish = false }) {
  const stackPositions = STACK_POSITION_CLASSES[Math.min(stackCount, 4)];
  const posClass =
    stackCount > 1 && stackPositions?.[stackIndex]
      ? stackPositions[stackIndex]
      : "left-1/2 top-1/2";

  return (
    <span
      className={`pointer-events-none absolute z-[8] grid -translate-x-1/2 -translate-y-1/2 place-items-center ${
        inHouse ? "h-[160%] w-[160%]" : "h-[140%] w-[140%]"
      } ${posClass}`}
      style={{ opacity: token.isAbandoned ? 0.55 : 1 }}
      title={`${token.playerName} · T${token.tokenIndex + 1} · ${tokenProgressLabel(token.progress)}`}
    >
      <TokenPin
        color={token.color}
        className={`block h-auto aspect-[100/125] -translate-y-[8%] drop-shadow-[0_1px_2px_rgba(0,0,0,0.35)] ${
          inFinish ? "w-[70%]" : "w-[calc(100%/15*0.92)]"
        }`}
      />
      <span className="absolute left-1/2 top-[34%] z-[9] min-w-[1.1em] -translate-x-1/2 -translate-y-1/2 rounded-full bg-[rgba(18,18,18,0.82)] px-[0.18em] text-center text-[clamp(7px,2cqw,10px)] font-extrabold leading-[1.2] text-white">
        {token.tokenIndex + 1}
      </span>
    </span>
  );
}

export function AdminLudoBoard({ players }) {
  const { yardTokenMap, boardEntries, finishTokens } = buildBoardTokenState(players);
  const finishCountByColor = finishTokens.reduce((counts, token) => {
    counts[token.color] = (counts[token.color] || 0) + 1;
    return counts;
  }, {});
  const finishSlotByColor = { red: 0, green: 0, yellow: 0, blue: 0 };

  return (
    <div className="mx-auto aspect-square w-full max-w-[22rem]">
      <div
        className="relative aspect-square h-full w-full overflow-hidden rounded-[10px] bg-white shadow-[0_0_0_2px_#424242,0_8px_20px_rgba(0,0,0,0.18)]"
        aria-label="Final Ludo board"
      >
        {COLORS.map((color) => (
          <div
            key={color}
            className={`pointer-events-none absolute z-[2] h-[40%] w-[40%] ${NEST_CLASSES[color]}`}
          >
            <div className="absolute inset-[12%] rounded-[4px] bg-white">
              {Array.from({ length: 4 }, (_, slotIndex) => {
                const token = yardTokenMap[color][slotIndex];
                return (
                  <div
                    key={slotIndex}
                    className={`absolute h-[18%] w-[18%] -translate-x-1/2 -translate-y-1/2 rounded-full shadow-[inset_0_0_0_1px_rgba(0,0,0,0.12)] ${SLOT_BG_CLASSES[color]} ${HOUSE_SLOT_POSITIONS[slotIndex]}`}
                  >
                    {token ? <TokenMarker token={token} inHouse /> : null}
                  </div>
                );
              })}
            </div>
          </div>
        ))}

        <CenterDiamond />

        <div className="absolute inset-0 z-[4] grid grid-cols-15 grid-rows-15">
          {Array.from({ length: 15 * 15 }, (_, index) => {
            const row = Math.floor(index / 15);
            const col = index % 15;
            const meta = getCellMeta(row, col);
            const tokens = boardEntries.get(meta.key) || [];
            const cellClasses = ["relative box-border min-h-0 min-w-0"];

            if (meta.isCenter) cellClasses.push("bg-transparent");
            if (meta.isPath && !meta.homeLane && !meta.startColor) {
              cellClasses.push("bg-white shadow-[inset_0_0_0_1px_rgba(66,66,66,0.45)]");
            }
            if (meta.homeLane) cellClasses.push(LANE_CELL_CLASSES[meta.homeLane] || "");
            if (meta.startColor) cellClasses.push(LANE_CELL_CLASSES[meta.startColor] || "");

            return (
              <div key={meta.key} className={cellClasses.join(" ")}>
                {meta.isStar ? <StarIcon /> : null}
                {meta.arrowColor ? <ArrowIcon color={meta.arrowColor} /> : null}
                {tokens.map((token, stackIndex) => (
                  <TokenMarker
                    key={token.id}
                    token={token}
                    stackIndex={stackIndex}
                    stackCount={tokens.length}
                  />
                ))}
              </div>
            );
          })}
        </div>

        {finishTokens.map((token) => {
          const finishCount = finishCountByColor[token.color] || 1;
          const finishSlot = finishSlotByColor[token.color] || 0;
          finishSlotByColor[token.color] = finishSlot + 1;
          const position = getHomeFinishCenterPercent(token.color, finishSlot, finishCount);
          return (
            <span
              key={`finish-${token.id}`}
              className="pointer-events-none absolute z-[9] h-[calc(100%/15)] w-[calc(100%/15)] -translate-x-1/2 -translate-y-1/2"
              style={{ left: `${position.left}%`, top: `${position.top}%` }}
            >
              <TokenMarker token={token} inFinish />
            </span>
          );
        })}
      </div>
    </div>
  );
}

export function PlayerTokenLegend({ players }) {
  return (
    <div className="space-y-3">
      {(players || []).map((player) => (
        <div key={player.userId} className="rounded-xl border border-[var(--color-line)] px-3 py-2.5">
          <div className="flex flex-wrap items-center gap-2">
            <span
              className="inline-block h-2.5 w-2.5 rounded-full"
              style={{ backgroundColor: colorHex(player.color) }}
            />
            <span className="text-sm font-semibold text-[var(--color-ink)]">{player.displayName}</span>
            {player.isAbandoned || player.isWinner ? (
              <span className="text-xs text-[var(--color-muted)]">
                {[player.isAbandoned ? "Left" : null, player.isWinner ? "Winner" : null]
                  .filter(Boolean)
                  .join(" · ")}
              </span>
            ) : null}
          </div>
          <div className="mt-2 flex flex-wrap gap-1.5">
            {(player.tokens || []).length === 0 ? (
              <span className="text-xs text-[var(--color-muted)]">No positions saved</span>
            ) : (
              (player.tokens || []).map((progress, index) => (
                <span
                  key={`${player.userId}-${index}`}
                  className="rounded-md bg-[#f4f7f5] px-2 py-0.5 text-xs font-medium text-[var(--color-ink)]"
                >
                  T{index + 1}: {tokenProgressLabel(progress)}
                </span>
              ))
            )}
          </div>
        </div>
      ))}
    </div>
  );
}
