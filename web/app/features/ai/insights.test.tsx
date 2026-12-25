import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import { addDays, indiaToday } from '~/features/analytics/period';
import { PlatformAnalytics } from '~/features/platform/analytics';
import type { Schemas } from '~/lib/api';
import { admin, boss, branch, mockApi, plan, renderAt } from '~/test-utils';
import { Insights } from './insights';

const owner = { ...boss, permissions: [...boss.permissions, 'report.revenue', 'ai.ask'] };
const all = ['ai.recommendations', 'ai.forecast', 'ai.profitability', 'ai.customers', 'ai.assistant'];
const price: Schemas['Recommendation'] = {
  id: 'r1', kind: 'PRICE_UP', headline: 'Biryani is one of your best sellers but keeps only 30% after ingredients. Try ₹15 more.', confidence: 0.95, level: 'HIGH',
  evidence: { menuItemId: 'b', plates: 1080, averagePrice: 30000, costPerPlate: 21000, marginPercent: 30, medianMarginPercent: 60, suggestedIncrease: 1500, days: 27, basis: 'Top quarter by plates sold, below the middle margin of your costed dishes, last 28 days.' },
  createdAt: '2026-12-25T00:00:00Z', refreshedAt: '2026-12-25T00:00:00Z',
};

test('suggestions show their evidence and can be marked done or dismissed', async () => {
  let open = [price];
  const calls = mockApi({ 'GET /me': { data: owner }, 'GET /me/entitlements': plan(all),
    'GET /insights/recommendations': (c) => ({ data: c.query.get('status') === 'OPEN' ? open : [] }),
    'POST /insights/recommendations/r1/apply': () => { open = []; return { data: { ...price, appliedAt: '2026-12-25T10:00:00Z' } }; },
    'POST /insights/recommendations/refresh': { data: [price] } });
  renderAt(<Insights />);
  const card = within(await screen.findByRole('article', { name: price.headline }));
  expect(card.getByText('High confidence (95%)')).toBeTruthy();
  await userEvent.click(card.getByText('Why'));
  expect(card.getByText('Top quarter by plates sold, below the middle margin of your costed dishes, last 28 days.')).toBeTruthy();
  expect(card.getByText('₹210.00')).toBeTruthy();
  expect(card.getByText('₹15.00')).toBeTruthy();
  await userEvent.click(card.getByRole('button', { name: 'Done it' }));
  expect(await screen.findByText(/Nothing to suggest right now/)).toBeTruthy();
  expect(calls.some((c) => c.method === 'POST' && c.path === '/insights/recommendations/r1/apply')).toBe(true);
  await userEvent.click(screen.getByRole('button', { name: 'Check again now' }));
  expect(await screen.findByRole('article', { name: price.headline })).toBeTruthy();
});

test('forecasts show their range, how sure they are and why, and drive what to buy', async () => {
  const day = addDays(indiaToday(), 1);
  mockApi({ 'GET /me': { data: owner }, 'GET /me/entitlements': plan(all), 'GET /branches': { data: [branch] },
    'GET /insights/recommendations': { data: [] },
    'GET /insights/forecasts': { data: { day, held: 1, lastRun: { startedAt: '2026-12-24T20:45:00Z', finishedAt: '2026-12-24T20:46:00Z', outcome: 'OK' },
      items: [{ branchId: 'b1', branch: 'Indiranagar', menuItemId: 'b', name: 'Biryani', expected: 40.2, low: 34, high: 46, modelError: 3.1, baselineError: 5.2, confidence: 'HIGH',
        explanation: 'Based on 56 open days of sales. Saturdays usually sell about 40% more than an average day.', historyDays: 56, madeOn: indiaToday() }] } },
    'GET /insights/purchase-plan': { data: { day, branchId: 'b1', branch: 'Indiranagar', dishesCovered: 1, uncovered: ['Thali'], basis: 'Forecast dishes × what one plate used.',
      ingredients: [{ ingredientId: 'p', name: 'Paneer', unit: 'g', expectedUse: 6000, highUse: 6900, onHand: 1500, buy: 5400 }] } } });
  renderAt(<Insights />);
  await userEvent.click(await screen.findByRole('tab', { name: 'Forecasts' }));
  const row = within((await screen.findByText('Biryani')).closest('tr')!);
  expect(row.getByText('40')).toBeTruthy();
  expect(row.getByText('34–46')).toBeTruthy();
  expect(row.getByText('Reliable')).toBeTruthy();
  expect(row.getByText(/Saturdays usually sell about 40% more/)).toBeTruthy();
  expect(screen.getByText(/1 dish is left out because the forecast did no better/)).toBeTruthy();
  const buy = within((await screen.findByText('Paneer')).closest('tr')!);
  expect(buy.getByText('5400 g')).toBeTruthy();
  expect(screen.getByText(/Not counted, as they have no reliable forecast: Thali/)).toBeTruthy();
});

test('the set questions answer with their sources, and typed questions wait for a model', async () => {
  let model = false;
  const calls = mockApi({ 'GET /me': { data: owner }, 'GET /me/entitlements': plan(all), 'GET /insights/recommendations': { data: [] },
    'GET /assistant/questions': () => ({ data: { modelConnected: model, questionsLeft: 300, questions: [{ id: 'BUSIEST_DAY', text: 'What is my busiest day?', feature: 'ai.assistant' }] } }),
    'POST /assistant/questions': (c) => ({ data: { conversationId: 'c1', questionId: (c.body as { questionId?: string }).questionId ?? null, rows: [], questionsLeft: model ? 299 : 300,
      answeredBy: model ? 'claude via Bedrock' : 'platform', text: model ? 'Biryani did well.' : 'Saturday is your busiest day: on average ₹24,000 from 60 orders.',
      sources: [{ tool: 'weekdays', arguments: {}, rows: 7 }] } }) });
  renderAt(<Insights />);
  await userEvent.click(await screen.findByRole('tab', { name: 'Ask' }));
  expect(await screen.findByText(/Typed questions need an AI model/)).toBeTruthy();
  expect(screen.queryByLabelText('Or type a question')).toBeNull();
  await userEvent.click(screen.getByRole('button', { name: 'What is my busiest day?' }));
  const answer = within(await screen.findByRole('article', { name: 'What is my busiest day?' }));
  expect(answer.getByText('Saturday is your busiest day: on average ₹24,000 from 60 orders.')).toBeTruthy();
  expect(answer.getByText('From: Sales by weekday (7 rows). Answered by the platform.')).toBeTruthy();
  expect(calls.find((c) => c.method === 'POST')!.body).toEqual({ questionId: 'BUSIEST_DAY' });

  model = true;
  await userEvent.click(screen.getByRole('button', { name: 'What is my busiest day?' }));
  await userEvent.type(await screen.findByLabelText('Or type a question'), 'How did Biryani do?');
  await userEvent.click(screen.getByRole('button', { name: 'Ask' }));
  expect(await screen.findByRole('article', { name: 'How did Biryani do?' })).toBeTruthy();
  expect(calls.filter((c) => c.method === 'POST').at(-1)!.body).toEqual({ question: 'How did Biryani do?', conversationId: 'c1' });
});

test('insights need Elite Plus, and each tab says so', async () => {
  mockApi({ 'GET /me': { data: owner }, 'GET /me/entitlements': plan([], all) });
  renderAt(<Insights />);
  expect(await screen.findByText(/Suggestions needs the Pro plan or higher/)).toBeTruthy();
  await userEvent.click(screen.getByRole('tab', { name: 'Ask' }));
  expect(await screen.findByText(/The assistant needs the Pro plan or higher/)).toBeTruthy();
});

test('profitability lists the lowest margins first and says when a dish has no cost', async () => {
  mockApi({ 'GET /me': { data: owner }, 'GET /me/entitlements': plan(all), 'GET /insights/recommendations': { data: [] },
    'GET /insights/profitability': { data: { from: '2026-11-28', to: '2026-12-25', revenue: 4000000, cost: 2100000, marginPercent: 41.2, items: [
      { menuItemId: 'b', name: 'Biryani', quantity: 100, revenue: 3000000, averagePrice: 30000, costPerPlate: 21000, marginPerPlate: 9000, marginPercent: 30, contribution: 900000, costedShare: 100 },
      { menuItemId: 's', name: 'Soup', quantity: 10, revenue: 100000, averagePrice: 10000, costPerPlate: null, marginPerPlate: null, marginPercent: null, contribution: null, costedShare: 0 }] } } });
  renderAt(<Insights />);
  await userEvent.click(await screen.findByRole('tab', { name: 'Profitability' }));
  expect(await screen.findByText('₹90.00 (30%)')).toBeTruthy();
  expect(screen.getByText('No recipe or stock use recorded')).toBeTruthy();
  expect(screen.getByText('41.2%')).toBeTruthy();
});

test('Super Admin sees platform totals only', async () => {
  mockApi({ 'GET /me': { data: admin }, 'GET /admin/analytics': { data: { from: '2026-11-26', to: '2026-12-25', restaurants: 12, activeRestaurants: 10, orderingRestaurants: 8, orders: 1250, sales: 52000000,
    averageOrder: 41600, days: [{ day: '2026-12-25', orders: 1250, sales: 52000000 }], plans: [{ plan: 'ELITE_PLUS', restaurants: 3 }], setQuestions: 40, modelQuestions: 0, openRecommendations: 9,
    lastForecastRun: { startedAt: '2026-12-24T20:45:00Z', finishedAt: '2026-12-24T20:46:00Z', outcome: 'OK', restaurants: 3, shown: 41 }, summariesAsOf: '2026-12-25T16:00:00Z' } } });
  renderAt(<PlatformAnalytics />);
  expect(await screen.findByText('₹5,20,000.00')).toBeTruthy();
  expect(screen.getByText('10 active, 8 took orders in 26 Nov–25 Dec')).toBeTruthy();
  expect(screen.getByText('Elite Plus')).toBeTruthy();
  expect(screen.getByText(/3 restaurants, 41 dishes shown/)).toBeTruthy();
});
