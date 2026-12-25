/** What each feature is called, grouped as the plans page shows them. The API speaks in codes. */
export const featureAreas: [string, [string, string][]][] = [
  ['Run the restaurant', [['restaurant.profile', 'Onboarding and restaurant profile'], ['menu.core', 'Menu, categories and visibility'], ['orders.core', 'Customer ordering and order management'],
    ['qr.ordering', 'QR ordering'], ['tables.core', 'Table management'], ['kitchen.display', 'Kitchen display and waiter app'], ['staff.roles', 'Employees, roles and permissions'],
    ['billing.basic', 'Basic billing and GST invoices'], ['dashboard.basic', 'Basic dashboard'], ['billing.split', 'Split and merge bills'], ['delivery.own', 'Own delivery and zones']]],
  ['Inventory', [['inventory.stock', 'Ingredients, stock, recipes and adjustments'], ['inventory.purchasing', 'Suppliers and purchases'], ['inventory.alerts', 'Low-stock alerts'], ['inventory.reports', 'Basic inventory reports']]],
  ['Payments and partners', [['payments.online', 'Online payments and refunds'], ['payments.tracking', 'Payment tracking and reconciliation'], ['register.shifts', 'Shift closing and cash register'],
    ['integrations.delivery', 'Zomato, Swiggy and other platforms']]],
  ['Analytics', [['analytics.sales', 'Revenue, sales and order reports'], ['analytics.inventory', 'Inventory analytics'], ['analytics.staff', 'Employee performance'], ['analytics.branch', 'Branch-level reporting']]],
  ['AI', [['ai.forecast', 'Sales, demand and peak-hour forecasts'], ['ai.recommendations', 'Menu, pricing, stock and growth recommendations'], ['ai.profitability', 'Wastage and menu profitability analysis'],
    ['ai.customers', 'Customer behaviour insights'], ['ai.assistant', 'Business questions in plain language']]],
];
export const featureName = (code: string) => featureAreas.flatMap(([, f]) => f).find(([c]) => c === code)?.[1] ?? code;
export const planNames: Record<string, string> = { BASIC: 'Basic', PRO: 'Pro', ELITE: 'Elite', ELITE_PLUS: 'Elite Plus' };
