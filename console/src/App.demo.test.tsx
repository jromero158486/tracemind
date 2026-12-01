import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, expect, it, vi } from 'vitest';
import { App } from './App';

vi.mock('./api/mode', () => ({ DEMO_MODE: true, DEMO_NOW: Date.UTC(2026, 10, 2, 12) }));

afterEach(() => vi.unstubAllGlobals());

it('explores all five demo scenarios and opens a trace without a backend', async () => {
  const fetch = vi.fn(() => { throw new Error('Demo contacted the backend'); });
  vi.stubGlobal('fetch', fetch);
  const user = userEvent.setup();
  render(<App />);

  expect(screen.getByText('Example data · no live backend')).toBeInTheDocument();
  expect(screen.queryByRole('checkbox', { name: /Auto-refresh/ })).not.toBeInTheDocument();

  for (const scenario of ['slow-query', 'n-plus-one', 'timeout', 'exception', 'pool-exhaustion']) {
    const button = await screen.findByTestId(`episode-${scenario}`);
    await user.click(button);
    await waitFor(() => expect(screen.getByTestId('incident-analysis')).toHaveAttribute('data-scenario', scenario));
    expect(button).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByTestId('recovery')).toBeInTheDocument();
  }

  const links = within(screen.getByTestId('incident-traces')).getAllByRole('button');
  await user.click(links[0]!);
  expect(await screen.findByTestId('waterfall')).toBeInTheDocument();
  expect(fetch).not.toHaveBeenCalled();
}, 15_000);
