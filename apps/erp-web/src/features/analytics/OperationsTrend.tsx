import { useState } from 'react';
import { CartesianGrid, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import { Panel, Table } from '../../components';
import { date, fmt, text } from '../../lib/format';
import { displayBusinessDate, metrics } from './operations';
import type { OperationCounts, OperationsReport } from './operations';

const metricKeys = Object.keys(metrics) as (keyof OperationCounts)[];

export function OperationsTrend({ report }: { report: OperationsReport }) {
  const [metric, setMetric] = useState<keyof OperationCounts>('salesOrders');
  const points = report.daily.map(({ date: day, counts }) => ({ day, value: counts[metric] }));
  const rows = report.daily.map(({ date: day, counts }) => ({ id: day, date: day, ...counts }));
  return (
    <>
      <Panel title="Daily trend" subtitle={`${report.timezone} business dates`}>
        <div className="analytics-trend-options">
          <label className="field">
            <span>Trend metric</span>
            <select
              value={metric}
              onChange={(event) => setMetric(event.target.value as keyof OperationCounts)}
            >
              {metricKeys.map((key) => (
                <option value={key} key={key}>
                  {metrics[key]}
                </option>
              ))}
            </select>
          </label>
        </div>
        <div className="analytics-trend">
          <ResponsiveContainer width="100%" height="100%">
            <LineChart data={points} title={`${metrics[metric]} by business date`}>
              <CartesianGrid vertical={false} stroke="var(--border)" strokeDasharray="3 4" />
              <XAxis
                dataKey="day"
                tickFormatter={date}
                tick={{ fill: 'var(--secondary)', fontSize: 11 }}
                minTickGap={32}
              />
              <YAxis allowDecimals={false} tick={{ fill: 'var(--secondary)', fontSize: 11 }} width={42} />
              <Tooltip
                content={({ active, payload }) => {
                  const point = active ? payload?.[0]?.payload : undefined;
                  return (
                    point && (
                      <div className="chart-tooltip">
                        <strong>{displayBusinessDate(point.day)}</strong>
                        <span>
                          {metrics[metric]} <b>{fmt(point.value)}</b>
                        </span>
                      </div>
                    )
                  );
                }}
              />
              <Line
                dataKey="value"
                name={metrics[metric]}
                stroke="var(--red)"
                strokeWidth={2}
                dot={points.length <= 14 ? { r: 3 } : false}
                isAnimationActive={false}
              />
            </LineChart>
          </ResponsiveContainer>
        </div>
      </Panel>
      <Panel title="Daily counts">
        <Table
          key={`${report.from}:${report.to}`}
          rows={rows}
          columns={[
            { label: 'Business date', key: 'date', render: (row) => displayBusinessDate(text(row.date)) },
            ...metricKeys.map((key) => ({ label: metrics[key], key })),
          ]}
          label="Operations counts by business date"
          pageSize={14}
        />
      </Panel>
    </>
  );
}
