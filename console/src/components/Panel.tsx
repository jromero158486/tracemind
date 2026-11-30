import type { ReactNode } from 'react';
import { ApiError } from '../api/client';

export interface PanelProps<T> {
  id: string;
  title: string;
  subtitle?: ReactNode;
  data: T | undefined;
  error: Error | undefined;
  loading: boolean;
  isEmpty: (data: T) => boolean;
  empty: ReactNode;
  stale: string | null;
  onRetry: () => void;
  actions?: ReactNode;
  children: (data: T) => ReactNode;
}

export function errorText(error: Error): string {
  if (error instanceof ApiError) {
    const where = error.upstream ? `${error.upstream}: ` : '';
    return `${where}${error.message}${error.status ? ` (HTTP ${error.status})` : ''}`;
  }
  return error.message;
}

/** Shared frame with explicit loading / error / empty / stale states. */
export function Panel<T>(props: PanelProps<T>) {
  const { id, title, data, error, loading } = props;
  const headingId = `${id}-title`;
  let body: ReactNode;
  let state: 'loading' | 'error' | 'empty' | 'ready';
  if (data === undefined && error) {
    state = 'error';
    body = (
      <div className="state state-error" role="alert">
        <p>
          <strong>Could not load {title.toLowerCase()}.</strong> {errorText(error)}
        </p>
        <button type="button" onClick={props.onRetry}>
          Retry
        </button>
      </div>
    );
  } else if (data === undefined) {
    state = 'loading';
    body = (
      <div className="state state-loading" role="status" aria-live="polite">
        <span className="spinner" aria-hidden="true" /> Loading {title.toLowerCase()}…
      </div>
    );
  } else if (props.isEmpty(data)) {
    state = 'empty';
    body = <div className="state state-empty">{props.empty}</div>;
  } else {
    state = 'ready';
    body = props.children(data);
  }
  return (
    <section className="panel" id={id} aria-labelledby={headingId} data-state={state} aria-busy={loading}>
      <header className="panel-header">
        <div className="panel-heading">
          <h2 id={headingId}>{title}</h2>
          {props.subtitle ? <p className="panel-subtitle">{props.subtitle}</p> : null}
        </div>
        <div className="panel-actions">
          {loading && data !== undefined ? (
            <span className="badge badge-muted" role="status">
              Refreshing…
            </span>
          ) : null}
          {props.actions}
        </div>
      </header>
      {props.stale && data !== undefined ? (
        <div className="state-stale" role="status" data-testid={`${id}-stale`}>
          <strong>Stale data.</strong> {props.stale}{' '}
          {error ? <span>({errorText(error)})</span> : null}{' '}
          <button type="button" className="link-button" onClick={props.onRetry}>
            Retry now
          </button>
        </div>
      ) : null}
      {body}
    </section>
  );
}
