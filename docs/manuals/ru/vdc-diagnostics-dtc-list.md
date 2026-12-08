# VDC (ДИАГНОСТИКА) — Список кодов неисправностей (DTC)

Раздел VEHICLE DYNAMICS CONTROL (VDC) (DIAGNOSTICS), п. 11 «List of Diagnostic Trouble Code (DTC)».

Это полный список кодов DTC с их детализированными кодами (detailed code — внутренний код VDCCM, используется для уточнения конкретной причины внутри одного «видимого» DTC Cxxxx). Это особенно важно для реализации в приложении диагностики: сканер по OBD/SSM обычно показывает код Cxxxx/Uxxxx, а точная причина (какой именно датчик/клапан/цепь) определяется по detailed code, который хранится в памяти VDCCM и считывается через Subaru Select Monitor (не является стандартным OBD-II PID).

Ссылки «См. VDC(diag)-NN» указывают на детальную процедуру диагностики в файлах `vdc-diagnostics-dtc-codes-*.md`.

## A: СПИСОК

| DTC | Detailed code | Элемент (Item) | Содержание диагностики | Диагностическая процедура (см.) |
|---|---|---|---|---|
| C0021 | 07B1H, 07B2H, 07C0H | Front Right ABS Sensor Circuit Open or Short | Обрыв/повышенный уровень сигнала переднего правого датчика скорости колеса ABS | VDC(diag)-40, DTC C0021 (процедура общая с DTC C0027, см. «RL WHEEL SPEED SENSOR CIRCUIT OPEN/HIGH INPUT») |
| C0022 | 0720H, 072FH, 0736H, 0737H, 0738H, 073AH, 073CH | Front Right ABS Sensor Signal | Неисправность сигнала переднего правого датчика скорости колеса ABS | VDC(diag)-43, DTC C0022 FRONT RIGHT ABS SENSOR SIGNAL |
| C0023 | 06B1H, 06B2H, 06C0H | Front Left ABS Sensor Circuit Open or Short | Обрыв/повышенный уровень сигнала переднего левого датчика скорости колеса ABS | VDC(diag)-40, DTC C0023 (процедура общая с C0027) |
| C0024 | 0620H, 062FH, 0636H, 0637H, 0638H, 063AH, 063CH | Front Left ABS Sensor Signal | Неисправность сигнала переднего левого датчика скорости колеса ABS | VDC(diag)-43, DTC C0024 FRONT LEFT ABS SENSOR SIGNAL |
| C0025 | 09B1H, 09B2H, 09C0H | Rear Right ABS Sensor Circuit Open or Short | Обрыв/повышенный уровень сигнала заднего правого датчика скорости колеса ABS | VDC(diag)-40, DTC C0025 (процедура общая с C0027) |
| C0026 | 0920H, 092FH, 0936H, 0937H, 0938H, 093AH, 093CH | Rear Right ABS Sensor Signal | Неисправность сигнала заднего правого датчика скорости колеса ABS | VDC(diag)-43, DTC C0026 REAR RIGHT ABS SENSOR SIGNAL |
| C0027 | 08B1H, 08B2H, 08C0H | Rear Left ABS Sensor Circuit Open or Short | Обрыв/повышенный уровень сигнала заднего левого датчика скорости колеса ABS | VDC(diag)-41, DTC C0027 REAR LEFT ABS SENSOR CIRCUIT OPEN OR SHORT |
| C0028 | 0820H, 082FH, 0836H, 0837H, 0838H, 083AH, 083CH | Rear Left ABS Sensor Signal | Неисправность сигнала заднего левого датчика скорости колеса ABS | VDC(diag)-44, DTC C0028 REAR LEFT ABS SENSOR SIGNAL |
| C0029 | 0A10H, 0A41H, 0A4BH, 0A4DH, 0A52H, 0A56H, 0A60H | Any of Wheel Sensors Signal | Неисправность сигнала датчика на одном из четырёх колёс | VDC(diag)-47, DTC C0029 ANY OF WHEEL SENSORS SIGNAL |
| C0031 | 0DB8H, 0DC0H, 0DC1H, 0DD0H | FR Hold Valve Malfunction | Неисправность переднего правого впускного соленоидного клапана в VDCCM&H/U | VDC(diag)-50, DTC C0031 FR HOLD VALVE MALFUNCTION |
| C0032 | 0EB8H, 0EC0H, 0EC1H, 0ED0H | FR Pressure Reducing Valve Malfunction | Неисправность переднего правого выпускного соленоидного клапана в VDCCM&H/U | VDC(diag)-50, DTC C0032 FR PRESSURE REDUCING VALVE MALFUNCTION |
| C0033 | 0BB8H, 0BC0H, 0BC1H, 0BD0H | FL Hold Valve Malfunction | Неисправность переднего левого впускного соленоидного клапана в VDCCM&H/U | VDC(diag)-50, DTC C0033 FL HOLD VALVE MALFUNCTION |
| C0034 | 0CB8H, 0CC0H, 0CC1H, 0CD0H | FL Pressure Reducing Valve Malfunction | Неисправность переднего левого выпускного соленоидного клапана в VDCCM&H/U | VDC(diag)-50, DTC C0034 FL PRESSURE REDUCING VALVE MALFUNCTION |
| C0035 | 11B8H, 11C0H, 11C1H, 11D0H | RR Hold Valve Malfunction | Неисправность заднего правого впускного соленоидного клапана в VDCCM&H/U | VDC(diag)-50, DTC C0035 RR HOLD VALVE MALFUNCTION |
| C0036 | 12B8H, 12C0H, 12C1H, 12D0H | RR Pressure Reducing Valve Malfunction | Неисправность заднего правого выпускного соленоидного клапана в VDCCM&H/U | VDC(diag)-50, DTC C0036 RR PRESSURE REDUCING VALVE MALFUNCTION |
| C0037 | 0FB8H, 0FC0H, 0FC1H, 0FD0H | RL Hold Valve Malfunction | Неисправность заднего левого впускного соленоидного клапана в VDCCM&H/U | VDC(diag)-50, DTC C0037 RL HOLD VALVE MALFUNCTION |
| C0038 | 10B8H, 10C0H, 10C1H, 10D0H | RL Pressure Reducing Valve Malfunction | Неисправность заднего левого выпускного соленоидного клапана в VDCCM&H/U | VDC(diag)-50, DTC C0038 RL PRESSURE REDUCING VALVE MALFUNCTION |
| C0039 | 0FB5H, 11B5H | Any One of Four Solenoid Valves | Неисправность соленоидного клапана на одном из четырёх колёс | VDC(diag)-50, DTC C0039 ANY ONE OF FOUR SOLENOID VALVES |
| C0041 | — | ECM | Неисправность модуля управления VDC | VDC(diag)-54, DTC C0041 ECM |
| C0041 | 1630H, 1645H, 16C0H | Parameter Selection Error | Ошибка выбора параметра модуля управления VDC | VDC(diag)-56, DTC C0041 PARAMETER SELECTION ERROR |
| C0042 | 0316H, 031CH, 0322H, 0324H | Power Supply Voltage Failure | Неисправность напряжения питания | VDC(diag)-57, DTC C0042 POWER SUPPLY VOLTAGE FAILURE |
| C0044 | 2921H | TCM Communication Circuit | Сбой связи CAN с модулем управления трансмиссией | VDC(diag)-59, DTC C0044 TCM COMMUNICATION CIRCUIT |
| C0045 | 2922H, 2932H | Incorrect VDC Control Module Specifications | Несоответствие спецификации модуля управления VDC | VDC(diag)-60, DTC C0045 INCORRECT VDC CONTROL MODULE SPECIFICATIONS |
| C0045 | 2923H | TCM Malfunction | Неисправность модуля управления АКПП | VDC(diag)-62, DTC C0045 TCM MALFUNCTION |
| C0047 | 1504H, 1505H, 1506H, 1507H, 1508H, 150EH, 1512H, 1514H, 1518H, 1519H, 151AH, 151DH, 151EH, 151FH, 1520H, 1531H, 1540H, 15C0H | CAN Communication | Некорректная связь CAN | VDC(diag)-63, DTC C0047 CAN COMMUNICATION |
| C0051 | 021FH, 0220H, 0221H, 0280H, 0281H, 02B0H, 02B1H, 02C0H | Valve Relay | Неисправность реле клапанов | VDC(diag)-65, DTC C0051 VALVE RELAY |
| C0052 | 0562H, 0574H, 0580H | Motor and Motor Relay Off Failure | Неисправность отключения мотора/реле мотора | VDC(diag)-67, DTC C0052 MOTOR AND MOTOR RELAY OFF FAILURE |
| C0052 | 05A0H | Motor and Motor Relay On Failure | Неисправность включения мотора/реле мотора | VDC(diag)-69, DTC C0052 MOTOR AND MOTOR RELAY ON FAILURE |
| C0052 | 0560H | Motor Malfunction | Неисправность мотора | VDC(diag)-70, DTC C0052 MOTOR MALFUNCTION |
| C0054 | 04B0H | BLS Circuit Open | Обрыв цепи выключателя стоп-сигнала (BLS) | VDC(diag)-71, DTC C0054 BLS CIRCUIT OPEN |
| C0054 | 043CH | BLS On Malfunction | Неисправность BLS в состоянии ON | VDC(diag)-73, DTC C0054 BLS ON MALFUNCTION |
| C0054 | 04C1H | BLS Off Malfunction | Неисправность BLS в состоянии OFF | VDC(diag)-75, DTC C0054 BLS OFF MALFUNCTION |
| C0056 | 1760H, 1770H, 1780H | G Sensor Signal | Аномальный сигнал датчика продольного ускорения | VDC(diag)-77, DTC C0056 G SENSOR SIGNAL |
| C0057 | 2931H | ECM Communication Circuit | Сбой связи CAN с модулем управления двигателем | VDC(diag)-79, DTC C0057 ECM COMMUNICATION CIRCUIT |
| C0057 | 2930H | ECM Control System | Запрет совместного управления с модулем управления двигателем | VDC(diag)-80, DTC C0057 ECM CONTROL SYSTEM |
| C0061 | 19B8H, 19C0H, 19C1H, 19D0H | Normal Opening Valve 1 Malfunction | Неисправность вторичного отсечного клапана (secondary cut) в VDCCM&H/U | VDC(diag)-51, DTC C0061 NORMAL OPENING VALVE 1 MALFUNCTION |
| C0062 | 1AB8H, 1AC0H, 1AC1H, 1AD0H | Normal Opening Valve 2 Malfunction | Неисправность первичного отсечного клапана (primary cut) в VDCCM&H/U | VDC(diag)-51, DTC C0062 NORMAL OPENING VALVE 2 MALFUNCTION |
| C0063 | 1BB8H, 1BC0H, 1BC1H, 1BD0H | Normal Closing Valve 1 Malfunction | Неисправность вторичного всасывающего клапана (secondary suction) в VDCCM&H/U | VDC(diag)-51, DTC C0063 NORMAL CLOSING VALVE 1 MALFUNCTION |
| C0064 | 1CB8H, 1CC0H, 1CC1H, 1CD0H | Normal Closing Valve 2 Malfunction | Неисправность первичного всасывающего клапана (primary suction) в VDCCM&H/U | VDC(diag)-52, DTC C0064 NORMAL CLOSING VALVE 2 MALFUNCTION |
| C0071 | 2130H | Steering Angle Sensor Offset Is Too Big | Избыточное смещение выходного сигнала датчика угла поворота руля | VDC(diag)-81, DTC C0071 STEERING ANGLE SENSOR OFFSET IS TOO BIG |
| C0071 | 2134H, 212EH, 2132H, 2136H, 2138H, 213CH, 2150H, 2151H | Change Range of Steering Angle Sensor Is Too Big | Избыточная скорость изменения выходного сигнала датчика угла поворота руля | VDC(diag)-83, DTC C0071 CHANGE RANGE OF STEERING ANGLE SENSOR IS TOO BIG |
| C0071 | 2152H, 2153H, 2154H, 2155H, 2156H, 2157H, 2158H, 2159H, 215AH | Steer Angle Sensor Op | Выходной сигнал датчика угла поворота руля | VDC(diag)-85, DTC C0071 STEER ANGLE SENSOR OP |
| C0071 | 2104H | Steering Angle Sensor Malfunction | Неисправность питания датчика угла поворота руля | VDC(diag)-87, DTC C0071 STEERING ANGLE SENSOR MALFUNCTION |
| C0072 | 1E1AH, 1E1EH, 1E22H, 1E26H, 1E28H, 1E2CH, 1E34H, 1E38H, 1E3AH, 1E3FH | Abnormal Yaw Rate Sensor Output | Аномальный выходной сигнал датчика скорости рысканья | VDC(diag)-89, DTC C0072 ABNORMAL YAW RATE SENSOR OUTPUT |
| C0072 | 1EB6H | Voltage Inputted to Yaw Rate Sensor Exceeds Specification | Выход за норму напряжения питания/выхода датчика скорости рысканья | VDC(diag)-91, DTC C0072 VOLTAGE INPUTTED TO YAW RATE SENSOR EXCEEDS SPECIFICATION |
| C0072 | 1E30H, 1EB7H, 1EBFH, 1EB5H, 1EBCH, 1EBDH, 1EBEH, 1EC0H | Change Range of Yaw Rate Sensor Signal Is Too Big | Избыточная скорость изменения сигнала датчика скорости рысканья | VDC(diag)-93, DTC C0072 CHANGE RANGE OF YAW RATE SENSOR SIGNAL IS TOO BIG |
| C0072 | 1EC2H, 1EC3H, 1EC4H, 1EC6H, 1ECEH, 1ECFH, 1ED0H, 1ED3H, 1ED4H, 1ED5H | Yaw Rate Sensor Communication | Сбой связи с датчиком скорости рысканья | VDC(diag)-95, DTC C0072 YAW RATE SENSOR COMMUNICATION |
| C0072 | 1EB9H, 1ED6H | Sensor Type Abnormal | Несоответствие типа датчика скорости рысканья | VDC(diag)-97, DTC C0072 SENSOR TYPE ABNORMAL |
| C0073 | 1D46H, 1D47H | Lateral G Sensor Offset Is Too Big | Избыточное смещение выходного сигнала датчика поперечного ускорения | VDC(diag)-97, DTC C0073 LATERAL G SENSOR OFFSET IS TOO BIG |
| C0073 | 1D44H, 1D45H | Abnormal Lateral G Sensor Output | Аномальный выходной сигнал датчика поперечного ускорения | VDC(diag)-97, DTC C0073 ABNORMAL LATERAL G SENSOR OUTPUT |
| C0073 | 1D49H | Excessive Lateral G Sensor Signal | Избыточный сигнал датчика поперечного ускорения | VDC(diag)-98, DTC C0073 EXCESSIVE LATERAL G SENSOR SIGNAL |
| C0074 | 1F4EH, 1F4FH, 1FB1H, 1FC0H | Pressure Sensor | Неисправность датчика давления | VDC(diag)-100, DTC C0074 PRESSURE SENSOR |
| C0075 | 2510H, 2520H | Reverse Signal | Аномальный сигнал заднего хода | VDC(diag)-101, DTC C0075 REVERSE SIGNAL |
| C0076 | 2610H, 2620H | Clutch Signal | Аномальный сигнал сцепления | VDC(diag)-103, DTC C0076 CLUTCH SIGNAL |
| C0081 | 2201H, 2202H | System Failure | Системная неисправность | VDC(diag)-106, DTC C0081 SYSTEM FAILURE |

**ПРИМЕЧАНИЕ:**
- «Detailed code» — внутренний шестнадцатеричный код VDCCM (с суффиксом H), более детально уточняющий причину в рамках одного DTC Cxxxx. Не путать со стандартными OBD-II DTC — эти коды специфичны для Subaru Select Monitor/VDCCM.
- Многие DTC (например C0021/C0023/C0025/C0027 — обрыв/замыкание цепи датчика колеса) диагностируются по единой процедуре, записанной под кодом C0027 (см. соответствующий файл).
- Группа C0031–C0039 — неисправности соленоидных клапанов гидроблока (по одному клапану впуска/выпуска на каждое колесо FR/FL/RR/RL).
- Группа C0061–C0064 — неисправности клапанов контура VDC высокого давления (primary/secondary cut/suction).
- Группа C0071 — все неисправности, связанные с датчиком угла поворота руля.
- Группа C0072 — все неисправности, связанные с датчиком скорости рысканья (yaw rate sensor), включая связь по внутренней шине с VDCCM.
- Группа C0073 — неисправности датчика поперечного ускорения (lateral G sensor); оба датчика (yaw rate и lateral G) физически объединены в одном блоке «Yaw rate & G sensor».

---

Источник: официальный FSM Subaru Forester SH9 2012 (USDM G8170BE), стр. PDF 3025-3134 (печатная VDC(diag)-34 — VDC(diag)-39).
