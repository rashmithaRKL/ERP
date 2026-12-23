---
id: analytics.operations
title: Review operations analytics
module: ANALYTICS
page: /analytics
roles: ADMIN, PLANNER
keywords: analytics, operations report, daily activity, trend, kpi, dashboard, activity by date
---
Operations analytics counts daily activity between two business dates: Sales orders created, Production postings, Delivery lines posted and Inspection decisions.

1. Open Operations analytics.
2. Under Reporting dates, set From and To (up to 366 days, ending today or earlier).
3. Choose Apply dates.
4. In Daily trend, pick a Trend metric to chart it day by day.

Dates are Asia/Colombo business dates. The page needs planner or administrator access.

---
id: analytics.demand-forecast
title: Forecast demand for a finished item
module: ANALYTICS
page: /forecasts
roles: ADMIN, PLANNER
keywords: forecast, demand forecast, sales forecast, predict demand, future demand, weekly forecast
---
Demand forecasts project weekly quantities for a finished item from its posted shipments (delivery allocations).

1. Open Demand forecasts.
2. Under Forecast settings, use Find a finished item and choose the Finished item.
3. Set the As-of date and the Horizon (1 to 12 weeks, default 4).
4. Read Weekly quantities: posted shipments and the forecast.

A forecast needs at least 12 completed weeks of history with shipments in at least four. Otherwise the page explains why (No posted shipments yet, Shipment history is too short, or Shipments are too sparse). Shipments can understate demand when stock was unavailable.

---
id: analytics.forecast-backtest
title: How the forecast method is chosen (backtest)
module: ANALYTICS
page: /forecasts
roles: ADMIN, PLANNER
keywords: backtest, forecast accuracy, mae, wape, forecast method, holdout, baseline
---
Each forecast compares two baselines, Last week and Four-week average, on a holdout period and picks the one with the lowest mean absolute error.

Backtest evidence shows each Baseline's Holdout estimate per week, Mean absolute error and Weighted absolute percentage error. The chosen method is then fitted again on all observed weeks.

Weeks begin Monday; the week containing the as-of date is excluded from training. Customer returns and credit notes do not reduce the shipped quantities.
