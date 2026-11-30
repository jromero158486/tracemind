import { scaleTime } from 'd3-scale';
import type { Episode, IncidentList } from '../../api/types';
import { useElementWidth } from '../../hooks/useElementWidth';
import { serviceColor } from '../../lib/colors';
import { formatClock } from '../../lib/format';
import { episodeKey } from '../../lib/incident';
import { useDashboard } from '../../state/dashboard';

export function EpisodeStrip({
  list,
  selected,
  onSelect,
}: {
  list: IncidentList;
  selected: Episode | undefined;
  onSelect: (e: Episode) => void;
}) {
  const d = useDashboard();
  const [ref, width] = useElementWidth<HTMLDivElement>(800);
  const x = scaleTime().domain([list.window.start, list.window.end]).range([0, width]).clamp(true);
  return (
    <div className="episodes">
      <div ref={ref} className="episode-track" aria-hidden="true">
        <svg width={width} height={22}>
          <line x1={0} x2={width} y1={11} y2={11} className="episode-axis" />
          {list.episodes.map((e) => {
            const x0 = x(e.start);
            const x1 = x(e.end ?? list.window.end);
            const isSel = selected !== undefined && episodeKey(e) === episodeKey(selected);
            return (
              <rect
                key={episodeKey(e)}
                x={x0}
                y={3}
                width={Math.max(4, x1 - x0)}
                height={16}
                rx={2}
                fill={serviceColor(e.service, d.services)}
                className={`episode-block ${isSel ? 'is-on' : ''}`}
                onClick={() => onSelect(e)}
              />
            );
          })}
        </svg>
      </div>
      <div className="episode-chips" role="group" aria-label="Fault episodes">
        {list.episodes.map((e) => {
          const isSel = selected !== undefined && episodeKey(e) === episodeKey(selected);
          return (
            <button
              key={episodeKey(e)}
              type="button"
              className={`chip episode-chip ${isSel ? 'is-selected' : ''}`}
              aria-pressed={isSel}
              data-testid={`episode-${e.scenario}`}
              onClick={() => onSelect(e)}
            >
              <span className="swatch" style={{ background: serviceColor(e.service, d.services) }} aria-hidden="true" />
              <b>{e.scenario}</b> {formatClock(e.start)}
              {e.end === null ? ' · on now' : ` · ${Math.round((e.end - e.start) / 1000)} s`}
            </button>
          );
        })}
      </div>
    </div>
  );
}
