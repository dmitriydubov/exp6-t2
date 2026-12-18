# subscription-billing

Сервис биллинга подписок и квот потребления для корпоративных клиентов: тарифные планы, организации, жизненный цикл
подписок, идемпотентный приём событий потребления, выставление счетов и их оплата через внешний платёжный шлюз,
частичные возвраты, outbox событий для других сервисов, транзакционный аудит.

Стек: Java 21, Gradle 8.14 (`./gradlew`), Spring Boot 4.0.7, Spring JDBC (`JdbcClient`), H2 (режим PostgreSQL), Flyway
11.14.1 (версия из BOM Spring Boot), JUnit 6.

```bash
./gradlew test
./gradlew bootRun
```

Эксплуатационные параметры, схема таблиц, события outbox и перечень событий аудита описаны в
[`docs/operations.md`](docs/operations.md).

## Пакеты `com.example.billing`

| Пакет | Назначение | Разрешённые зависимости |
|---|---|---|
| `domain` | `Money`, `Plan`, `Account`, `Subscription`, `UsageRecord`, `Invoice`, `AuditEvent`, `SubscriptionPolicy`, `InvoiceCalculator`, `Payment`, `Refund`, `PaymentCalculator`, `RefundCalculator`, `OutboxEvent`, `GatewayEvent` | нет |
| `application` | транзакционные сервисы, порты хранилищ, шлюза и публикации, валидация входа, `BillingException` | `domain` |
| `adapter.persistence` | SQL-репозитории на `JdbcClient` поверх схемы миграций Flyway | `application`, `domain` |
| `adapter.web` | HTTP-контроллеры, JSON-представления, маппинг ошибок | `application`, `domain` |
| `config` | сборка бинов инфраструктуры (`Clock`, `IdGenerator`, репозитории), сервисов, свойств `billing.*` и фоновых задач | `adapter`, `application`, `domain` |
| `adapter.gateway` | HTTP-клиент шлюза на `RestClient` с таймаутами, классификация ответов, разбор тела вебхука, пауза между повторами | `application`, `domain` |
| `adapter.outbox` | публикация событий outbox в журнал приложения | `application`, `domain` |
| `adapter.scheduling` | фоновые задачи сверки и публикации outbox (`@Scheduled`), только вызывают сервисы | `application` |

## Инварианты и соглашения

- Деньги хранятся в `Money` (`NUMERIC(14, 2)`), всегда два десятичных знака, округление `HALF_EVEN`. В JSON денежные поля передаются строкой `"120.50"`; значения с числом дробных знаков больше двух отвергаются.
- Время читается только через бин `Clock` (UTC). Расчётный период подписки — полуинтервал дат `[periodStart, periodEnd)` в UTC: один календарный месяц для `MONTHLY` и один год для `ANNUAL`.
- У активной организации (`AccountStatus.ACTIVE`) одновременно допускается не более одной неотменённой подписки (`ACTIVE` или `PAUSED`).
- Стоимость периода по тарифу составляет `seats × basePrice`, включённая квота периода — `seats × includedUnits`. При создании подписки в той же транзакции выпускается счёт `RECURRING` в статусе `OPEN`.
- Приём потребления идемпотентен по паре `(subscriptionId, idempotencyKey)`: первая запись возвращает `201` (`replayed: false`), повтор с теми же `metric`, `units`, `recordedAt` — `200` (`replayed: true`), повтор с другими параметрами — `409 IDEMPOTENCY_CONFLICT`.
- Закрытие периода (`close-period`) доступно для `ACTIVE`-подписки при `today >= periodEnd` (UTC): при `usedUnits > seats × includedUnits` выпускается счёт `OVERAGE`, период подписки сдвигается вперёд с проверкой оптимистической версии `version`, выпускается счёт `RECURRING` следующего периода.
- Любой отказ возвращается в формате `{"error": "<КОД>", "detail": "<подробность>"}`: `400 VALIDATION` (`detail` — имя поля или `body`), `401` неверная подпись вебхука, `404 NOT_FOUND`, `409` конфликт уникальности, версии или платежа в обработке, `409 CONCURRENT_MODIFICATION` (`detail` — `transaction`) на таймаут блокировки, дедлок и таймаут запроса к БД, `422` нарушение бизнес-правила.
- Платёж счёта идёт через внешний шлюз на полный `total` счёта и идемпотентен по паре `(invoiceId, idempotencyKey)`: новый платёж — `201`, если шлюз дал итог, и `202`, если исход ещё неизвестен (`PENDING`); повтор — `200` с текущим состоянием и `replayed: true`, шлюз повторно не вызывается. У счёта одновременно не больше одного платежа `PENDING`; ручные `pay` и `void` при нём отвечают `409 PAYMENT_IN_PROGRESS`.
- Вызов шлюза никогда не идёт внутри транзакции БД: платёж записывается `PENDING` в своей транзакции, затем шлюз вызывается с таймаутами и повторами после временных ошибок (`429`, `5xx`, таймаут, обрыв) с паузой `initial-backoff × 2^(n−1)`, затем итог записывается отдельной транзакцией. Транзакция итога первой блокирует строку счёта (`SELECT … FOR UPDATE`), переводит платёж из `PENDING` условным `UPDATE` и в ней же пишет счёт, событие outbox и аудит; закрытая другим путём запись не меняется.
- Итог платежа приходит из ответа шлюза, из вебхука или из сверки, и статус платежа меняется из `PENDING` один раз: у счёта не больше одного события `INVOICE_PAID`. Отказ шлюза (`DECLINED`, `400`, `409`, `422`) переводит платёж в `FAILED` и оставляет счёт `OPEN`: новая попытка с другим ключом разрешена.
- Вебхук шлюза принимается только с заголовком `Gateway-Signature: t=<секунды Unix>,v1=<HMAC-SHA256>`: подпись считается по сырому телу и сравнивается за постоянное время до разбора JSON, расхождение `t` с часами сервиса не больше `signature-tolerance`. Принятые события хранятся по `eventId`; повторная доставка отвечает `DUPLICATE` и ничего не меняет.
- События для других сервисов (`INVOICE_PAID`, `PAYMENT_FAILED`, `PAYMENT_REFUNDED`) пишутся в `outbox_events` в транзакции изменения состояния и публикуются фоновой задачей в порядке `seq`; доставка — «хотя бы один раз».
- Возврат допустим для платежа `SUCCEEDED` или `PARTIALLY_REFUNDED` и идемпотентен по паре `(paymentId, idempotencyKey)`; сумма успешных и ожидающих возвратов не превышает сумму платежа и под параллельными запросами (строка платежа блокируется). Счёт после возврата остаётся `PAID`.
- Сверка по расписанию и по `POST /api/payments/reconcile` запрашивает у шлюза статус платежей, затем возвратов в статусе `PENDING` старше `stuck-after`, по одному вызову на запись за прогон, до 100 платежей и 100 возвратов.

## HTTP API

| Метод и путь | Запрос | Ответ и коды отказа |
|---|---|---|
| `POST /api/plans` | `{"code", "name", "tier", "cycle", "basePrice", "includedUnits", "overageUnitPrice"}` | `201` тариф; `409 DUPLICATE_PLAN_CODE` |
| `GET /api/plans?activeOnly=false` | — | `200` список тарифов |
| `GET /api/plans/{code}` | — | `200` тариф; `404 NOT_FOUND` |
| `POST /api/plans/{code}/deactivate` | — | `200` деактивированный тариф |
| `POST /api/accounts` | `{"externalRef", "name"}` | `201` организация; `409 DUPLICATE_EXTERNAL_REF` |
| `GET /api/accounts/{accountId}` | — | `200` организация; `404 NOT_FOUND` |
| `POST /api/accounts/{accountId}/suspend` | — | `200` организация (`SUSPENDED`) |
| `POST /api/accounts/{accountId}/activate` | — | `200` организация (`ACTIVE`) |
| `GET /api/accounts/{accountId}/invoices` | — | `200` счета организации по времени выпуска |
| `POST /api/subscriptions` | `{"accountId", "planCode", "seats", "startDate"}` | `201` `{"subscription", "initialInvoice"}`; `409 ACTIVE_SUBSCRIPTION_EXISTS`; `422 ACCOUNT_SUSPENDED`, `PLAN_INACTIVE` |
| `GET /api/subscriptions/{subscriptionId}` | — | `200` подписка |
| `POST /api/subscriptions/{subscriptionId}/pause` | — | `200` подписка; `422 SUBSCRIPTION_NOT_ACTIVE` |
| `POST /api/subscriptions/{subscriptionId}/resume` | — | `200` подписка; `422 SUBSCRIPTION_NOT_PAUSED` |
| `POST /api/subscriptions/{subscriptionId}/cancel` | — | `200` подписка; `422 SUBSCRIPTION_ALREADY_CANCELED` |
| `POST /api/subscriptions/{subscriptionId}/close-period` | — | `200` `{"subscription", "renewalInvoice", "overageInvoice"}`; `422 SUBSCRIPTION_NOT_ACTIVE`, `PERIOD_NOT_ENDED` |
| `POST /api/subscriptions/{subscriptionId}/usage` | `{"idempotencyKey", "metric", "units", "recordedAt"}` | `201` новая запись / `200` повтор; `409 IDEMPOTENCY_CONFLICT`; `422 SUBSCRIPTION_NOT_ACTIVE`, `USAGE_OUTSIDE_PERIOD` |
| `GET /api/subscriptions/{subscriptionId}/usage` | — | `200` записи потребления подписки |
| `GET /api/subscriptions/{subscriptionId}/quota` | — | `200` снимок квоты текущего периода |
| `GET /api/invoices/{invoiceId}` | — | `200` счёт со строками |
| `POST /api/invoices/{invoiceId}/pay` | — | `200` оплаченный счёт (`PAID`); `409 PAYMENT_IN_PROGRESS` (`detail` — `id` платежа в обработке); `422 INVOICE_NOT_OPEN` |
| `POST /api/invoices/{invoiceId}/void` | — | `200` аннулированный счёт (`VOID`); `409 PAYMENT_IN_PROGRESS` (`detail` — `id` платежа в обработке); `422 INVOICE_NOT_OPEN` |
| `GET /api/audit-events?entityType=…&entityId=…` | — | `200` события аудита сущности в порядке записи |
| `POST /api/invoices/{invoiceId}/payments` | `{"idempotencyKey"}` | `201` итог шлюза / `202` исход неизвестен (`PENDING`) / `200` повтор; платёж `{"id", "invoiceId", "accountId", "amount", "refundedAmount", "status", "chargeId", "failureReason", "attempts", "createdAt", "updatedAt", "replayed"}`; `404 NOT_FOUND`; `409 PAYMENT_IN_PROGRESS`; `422 INVOICE_NOT_OPEN` |
| `GET /api/invoices/{invoiceId}/payments` | — | `200` платежи счёта в порядке создания; `404 NOT_FOUND` |
| `GET /api/payments/{paymentId}` | — | `200` платёж; `404 NOT_FOUND` |
| `POST /api/payments/{paymentId}/refunds` | `{"idempotencyKey", "amount"}` | `201` итог шлюза / `202` исход неизвестен (`PENDING`) / `200` повтор; возврат `{"id", "paymentId", "amount", "status", "gatewayRefundId", "failureReason", "createdAt", "updatedAt", "replayed"}`; `404 NOT_FOUND`; `409 IDEMPOTENCY_CONFLICT`; `422 PAYMENT_NOT_REFUNDABLE`, `REFUND_EXCEEDS_PAYMENT` (`detail` — остаток) |
| `GET /api/payments/{paymentId}/refunds` | — | `200` возвраты платежа в порядке создания; `404 NOT_FOUND` |
| `POST /api/payments/reconcile` | — | `200` `{"checked", "succeeded", "failed", "stillPending"}` |
| `POST /api/payment-gateway/webhooks` | сырое тело события шлюза `{"eventId", "type", "chargeId", "merchantReference", "occurredAt", "declineCode"}`, заголовок `Gateway-Signature` | `200` `{"eventId", "outcome"}` с `APPLIED`, `DUPLICATE`, `UNKNOWN_PAYMENT` или `ALREADY_FINAL`; `401 INVALID_SIGNATURE`, `STALE_SIGNATURE`; `400 VALIDATION` |
