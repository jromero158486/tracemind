import { createContext, useContext } from 'react';
import type { TimeSelection } from '../lib/time';

export interface DashboardState {
  selection: TimeSelection;
  setSelection: (s: TimeSelection) => void;
  live: boolean;
  setLive: (live: boolean) => void;
  refreshIntervalMs: number | null;
  /** All services known to Jaeger (minus excluded ones). */
  services: string[];
  /** Service filter; empty = all services. */
  selected: string[];
  setSelected: (services: string[]) => void;
  toggleService: (service: string) => void;
  /** Coordinated highlighting across map, charts and trace list. */
  highlight: string | null;
  setHighlight: (service: string | null) => void;
  hoverTime: number | null;
  setHoverTime: (t: number | null) => void;
  refreshToken: number;
  openTrace: (traceId: string) => void;
}

export const DashboardContext = createContext<DashboardState | null>(null);

export function useDashboard(): DashboardState {
  const ctx = useContext(DashboardContext);
  if (!ctx) throw new Error('useDashboard must be used inside <DashboardContext.Provider>');
  return ctx;
}

export function isVisible(service: string, selected: readonly string[]): boolean {
  return selected.length === 0 || selected.includes(service);
}
