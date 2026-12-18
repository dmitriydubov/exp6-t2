# Эксплуатация `subscription-billing`

Сводка конфигурации, таблиц реляционного хранилища, событий outbox и событий транзакционного аудита. Описание предметной модели и HTTP API приведено в [`README.md`](../README.md).

## Свойства конфигурации (`application.properties`)

| Свойство | Значение по умолчанию | Назначение |
|---|---|---|
| `spring.application.name` | `subscription-billing` | Имя сервиса в контексте Spring Boot |
| `spring.datasource.url` | `jdbc:h2:mem:billing;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1` | Встроенная БД H2 в режиме совместимости с PostgreSQL |
| `spring.datasource.driver-class-name` | `org.h2.Driver` | JDBC-драйвер хранилища |
| `spring.sql.init.mode` | `never` | Скрипты инициализации Spring выключены: схему создают и обновляют миграции Flyway из `classpath:db/migration` |
| `billing.gateway.base-url` | `http://localhost:8099` | Адрес платёжного шлюза |
| `billing.gateway.connect-timeout` | `PT1S` | Таймаут установки соединения со шлюзом |
| `billing.gateway.read-timeout` | `PT2S` | Таймаут ответа шлюза |
| `billing.gateway.max-attempts` | `3` | Вызовов шлюза на одно списание или один возврат: первый и повторы после временных ошибок |
| `billing.gateway.initial-backoff` | `PT0.2S` | Пауза перед вторым вызовом; каждая следующая вдвое больше |
| `billing.gateway.currency` | `USD` | Валюта списаний |
| `billing.gateway.webhook-secret` | `${BILLING_GATEWAY_WEBHOOK_SECRET:local-dev-secret}` | Ключ HMAC-SHA256 подписи вебхуков; в эксплуатации задаётся переменной окружения `BILLING_GATEWAY_WEBHOOK_SECRET`, значение по умолчанию — только для локального запуска |
| `billing.gateway.signature-tolerance` | `PT5M` | Допустимое расхождение времени подписи вебхука и часов сервиса |
| `billing.payments.stuck-after` | `PT15M` | Возраст платежа или возврата `PENDING`, после которого его проверяет сверка; должен быть больше длительности цепочки вызовов шлюза (с умолчаниями до 9,6 с) |
| `billing.payments.reconcile-interval` | `PT1M` | Период фоновой сверки; первый прогон — через интервал после старта |
| `billing.outbox.publish-interval` | `PT1S` | Период фоновой публикации событий outbox |

## Переменные окружения

| Переменная | Свойство | Назначение |
|---|---|---|
| `BILLING_GATEWAY_WEBHOOK_SECRET` | `billing.gateway.webhook-secret` | Секрет подписи вебхуков платёжного шлюза; не пишется в журналы, ответы, аудит и outbox |

## Фоновые задачи

| Задача | Период | Что делает |
|---|---|---|
| Сверка зависших операций | `billing.payments.reconcile-interval` | Запрашивает у шлюза статус платежей, затем возвратов `PENDING` старше `stuck-after` (до 100 и 100 за прогон) и записывает итог |
| Публикация outbox | `billing.outbox.publish-interval` | Передаёт до 100 неопубликованных событий в порядке `seq` адаптеру публикации и ставит `published_at`; сбой останавливает партию, следующий прогон начинает с этого события |

Задачи выполняет автонастроенный планировщик Spring с одним потоком: сверка и публикация идут по очереди. Обе задачи
рассчитаны на один экземпляр сервиса.

## Реляционная схема (миграции Flyway в `src/main/resources/db/migration`)

Схема создаётся версионными миграциями Flyway при старте приложения: `V1__baseline.sql` — исходная схема сервиса,
`V2__payments.sql` — платежи, возвраты, outbox и принятые события шлюза. Применённые версии записаны в таблице
`flyway_schema_history`; изменение уже применённой миграции ломает её контрольную сумму, поэтому схема меняется только
новой версией.

| Таблица | Ключи и ограничения | Назначение |
|---|---|---|
| `plans` | `PRIMARY KEY (code)` | Каталог тарифных планов (`MONTHLY` / `ANNUAL`, базовая ставка за место, квота за место, ставка перерасхода) |
| `accounts` | `PRIMARY KEY (id)`, `UNIQUE (external_ref)` | Организации-клиенты и их статус (`ACTIVE`, `SUSPENDED`) |
| `subscriptions` | `PRIMARY KEY (id)`, `FOREIGN KEY (account_id, plan_code)`, поле `version` | Подписки, границы текущего периода `[period_start, period_end)` и версия оптимистической блокировки |
| `usage_records` | `PRIMARY KEY (id)`, `UNIQUE (subscription_id, idempotency_key)` | События потребления ресурсов с защитой от дублей |
| `invoices` | `PRIMARY KEY (id)`, `FOREIGN KEY (subscription_id, account_id)` | Выставленные счета (`RECURRING`, `OVERAGE`) и их статус (`OPEN`, `PAID`, `VOID`) |
| `invoice_lines` | `PRIMARY KEY (id)`, `FOREIGN KEY (invoice_id) ON DELETE CASCADE` | Строки счёта в порядке `line_order` |
| `audit_events` | `PRIMARY KEY (id)`, `UNIQUE (seq)` | Журнал доменных событий, записываемый в одной транзакции с изменением состояния |
| `payments` | `PRIMARY KEY (id)`, `UNIQUE (seq)`, `UNIQUE (invoice_id, idempotency_key)`, `FOREIGN KEY (invoice_id, account_id)`, индекс `(status, created_at)` | Платежи счетов через шлюз: сумма, возвращённая сумма, статус, `charge_id`, причина отказа, число вызовов шлюза |
| `refunds` | `PRIMARY KEY (id)`, `UNIQUE (seq)`, `UNIQUE (payment_id, idempotency_key)`, `FOREIGN KEY (payment_id)`, индекс `(status, created_at)` | Возвраты платежей: сумма, статус, `gateway_refund_id`, причина отказа |
| `outbox_events` | `PRIMARY KEY (id)`, `UNIQUE (seq)`, индекс `(published_at, seq)` | События для других сервисов; `published_at` пуст до публикации |
| `payment_gateway_events` | `PRIMARY KEY (event_id)` | Принятые вебхуки шлюза для дедупликации по `eventId` |
| `flyway_schema_history` | таблица Flyway | Применённые версии миграций |

## События outbox (`outbox_events`)

| `event_type` | `aggregate_type`, `aggregate_id` | `payload` | Когда записывается |
|---|---|---|---|
| `INVOICE_PAID` | `INVOICE`, `id` счёта | `{"invoiceId", "accountId", "subscriptionId", "paymentId", "amount", "paidAt"}` | Счёт переведён в `PAID` успешным платежом через шлюз (ответ шлюза, вебхук или сверка) |
| `PAYMENT_FAILED` | `PAYMENT`, `id` платежа | `{"paymentId", "invoiceId", "reason"}` | Платёж переведён в `FAILED` |
| `PAYMENT_REFUNDED` | `PAYMENT`, `id` платежа | `{"paymentId", "refundId", "amount", "refundedTotal"}` | Возврат платежа прошёл успешно |

Деньги в `payload` — строки с двумя знаками, `paidAt` — ISO-8601 в UTC. Ручная оплата `POST /api/invoices/{id}/pay`
события outbox не пишет. Адаптер публикации пишет событие в журнал приложения (`id`, `seq`, `eventType`,
`aggregateType`, `aggregateId`, `payload`).

## События аудита

| `entity_type` | `event_type` | Когда записывается |
|---|---|---|
| `ACCOUNT` | `ACCOUNT_CREATED` | Создание организации |
| `ACCOUNT` | `ACCOUNT_SUSPENDED` | Перевод активной организации в `SUSPENDED` |
| `ACCOUNT` | `ACCOUNT_ACTIVATED` | Возврат приостановленной организации в `ACTIVE` |
| `SUBSCRIPTION` | `SUBSCRIPTION_CREATED` | Оформление новой подписки |
| `SUBSCRIPTION` | `SUBSCRIPTION_PAUSED` | Приостановка активной подписки |
| `SUBSCRIPTION` | `SUBSCRIPTION_RESUMED` | Возобновление приостановленной подписки |
| `SUBSCRIPTION` | `SUBSCRIPTION_CANCELED` | Отмена подписки |
| `SUBSCRIPTION` | `PERIOD_CLOSED` | Закрытие расчётного периода и переход к следующему |
| `INVOICE` | `INVOICE_ISSUED` | Выпуск счёта (`RECURRING` или `OVERAGE`) |
| `INVOICE` | `INVOICE_PAID` | Оплата открытого счёта: ручная или успешным платежом через шлюз (payload `total=…`) |
| `INVOICE` | `INVOICE_VOIDED` | Аннулирование открытого счёта |
| `PAYMENT` | `PAYMENT_SUCCEEDED` | Платёж через шлюз переведён в `SUCCEEDED` (payload `invoiceId=…,amount=…,chargeId=…`) |
| `PAYMENT` | `PAYMENT_REFUNDED` | Успешный возврат платежа (payload `refundId=…,amount=…,refundedTotal=…`) |
