# Konlyut v1.1.0 — Windows Release

## English

- Konlyut comes to Windows for the first time, with an installer and a Portable ZIP. Both bundle Java. Windows adds a desktop layout, a system tray icon, optional startup, and global shortcuts. `Ctrl+Alt+C` converts selected text by default.
- Android and Windows now share the conversion core and custom theme format. Both can choose a rate source. ExchangeRate.fun and Currency API join ExchangeRate-API.
- Android can remember currency choices across related forms of a designation and manage saved rules in Settings. Amount editing and copying have also been updated.
- Optional Steam integration on Windows adds converted prices in the Steam client's store. Choose the currency and appearance, optionally convert pre-discount prices, or toggle converted prices with `Ctrl+Alt+X`. The feature is off by default and requires consent. It checks the local debugger and permitted store pages. The first display currency follows the Windows regional settings. Automatic shutdown on full exit is on by default for a debugging session Konlyut launched, subject to safety checks. The informational exit reminder can be turned off.

> [!WARNING]
> The high-severity risk identified in the audit remains open. Steam integration is unofficial and uses Steam's debug mode. Other local programs may reach the debugger, which can put the account at risk. Automatic shutdown reduces exposure time. The debugger may stay active after Konlyut exits or crashes. Fully exit Steam and start it normally to end debugging. The integration does not modify games or anti-cheat systems. Valve may still enforce its terms.

| File | Requirements |
| --- | --- |
| `Konlyut-v1.1.0.apk` | Android 8.0 or later. Updates the official 1.0.0 APK in place. |
| `Konlyut-Windows-v1.1.0.exe` | Windows 10 or 11 x64. Run the installer. |
| `Konlyut-Windows-Portable-v1.1.0.zip` | Windows 10 or 11 x64. Extract the entire archive and run `Konlyut.exe`. The profile stays in `data`. |

Windows executables are unsigned. SmartScreen may show a warning.

## Русский

- Konlyut впервые выходит на Windows в виде установщика и портативного ZIP. В обоих уже есть Java. В Windows доступны интерфейс для компьютера, системный трей, автозагрузка по желанию и глобальные горячие клавиши. По умолчанию `Ctrl+Alt+C` конвертирует выделенный текст.
- В Android и Windows теперь общее валютное ядро и формат пользовательских тем. Можно выбирать источник курсов. К ExchangeRate-API добавились ExchangeRate.fun и Currency API.
- Android умеет запоминать выбор валюты сразу для родственных вариантов обозначения и редактировать сохранённые правила в настройках. Обновлены ввод и копирование сумм.
- Добровольная интеграция со Steam в Windows добавляет пересчитанные цены в магазин клиента. Можно выбрать валюту и оформление, пересчитывать цены до скидки по желанию и переключать видимость через `Ctrl+Alt+X`. Интеграция выключена по умолчанию и требует согласия. Konlyut проверяет локальный отладчик и разрешённые страницы магазина. Исходный выбор валюты отображения зависит от региональных настроек Windows. Автоматическое закрытие при полном выходе включено по умолчанию и применяется к запущенному Konlyut сеансу после проверок безопасности. Информационное напоминание при выходе можно отключить.

> [!WARNING]
> Высокий риск, выявленный в аудите, остаётся открытым. Неофициальная интеграция использует режим отладки Steam. Другие программы на компьютере могут получить к нему доступ, что создаёт риск для аккаунта. Автоматическое закрытие уменьшает время доступности порта. Отладчик может остаться активным после выхода или сбоя Konlyut. Чтобы закончить отладку, полностью выйдите из Steam и запустите его обычным способом. Интеграция не меняет игры и античиты, но Valve по-прежнему может применять свои правила.

| Файл | Требования |
| --- | --- |
| `Konlyut-v1.1.0.apk` | Android 8.0 и новее. Устанавливается поверх официальной версии 1.0.0. |
| `Konlyut-Windows-v1.1.0.exe` | Windows 10 или 11 x64. Запустите установщик. |
| `Konlyut-Windows-Portable-v1.1.0.zip` | Windows 10 или 11 x64. Распакуйте архив целиком и запустите `Konlyut.exe`. Профиль хранится в `data`. |

Файлы Windows не подписаны, поэтому SmartScreen может показать предупреждение.
