# 2015 USDM STI (`AE5R100V` / `AE5R200V`) SH7058 ROM Architecture & Hook Map

All addresses below were verified directly via Capstone SH-2E disassembly of `AE5R100V.hex` and `AE5R200V.hex` (and cross-checked against `AE5L500V.hex` and `AE5L700V.hex` for 2013 USDM STI).

---

## 1. Contiguous Free Flash Space (`0xFF` Padding) for Custom Patches

Both 2015 revisions have **>72 KiB** of contiguous `0xFF` flash suitable for Speed Density, Flex Fuel (`D10`), Fuel-Rail Pressure Safety (`D11`), and Rotational Idle code + tables (all covered by the 12-block SH7058 checksum engine in `StiChecksum.java`):

| Revision | Block 1 (Code-adjacent) | Block 2 (Cal-adjacent) | Block 3 | Block 4 |
|---|---|---|---|---|
| `AE5R100V` | `0x0B6348..0x0BB400` (`20.2 KiB`) | `0x0F079C..0x0F8900` (`32.3 KiB`) | `0x0FA7E4..0x0FC000` (`6.0 KiB`) | `0x0FC004..0x0FFAF8` (`14.7 KiB`) |
| `AE5R200V` | `0x0B6504..0x0BB400` (`19.7 KiB`) | `0x0F0938..0x0F8900` (`31.9 KiB`) | `0x0FA7E4..0x0FC000` (`6.0 KiB`) | `0x0FC004..0x0FFAF8` (`14.7 KiB`) |
| `AE5L500V` | `0x0B395C..0x0BB400` (`30.7 KiB`) | `0x0DD9C0..0x0F8900` (`107.8 KiB`) | `0x0FA390..0x0FC000` (`7.1 KiB`) | `0x0FC004..0x0FFAF8` (`14.7 KiB`) |
| `AE5L700V` | `0x0B3B64..0x0BB400` (`30.2 KiB`) | `0x0DD9D8..0x0F8900` (`107.8 KiB`) | `0x0FA390..0x0FC000` (`7.1 KiB`) | `0x0FC004..0x0FFAF8` (`14.7 KiB`) |

---

## 2. Core Sensor ADC Channels & RAM Variables (`AE5R100V` / `AE5R200V`)

All raw 16-bit ADC words in `0xFFFF4024+offset` convert to volts via `V = raw * (5.0 / 65536.0)` (`7.6293945e-5 V/count`):

| Signal / Subaru Pin | SSM2 PID | Raw ADC RAM | Processed RAM Float (`AE5R100V` / `AE5R200V`) | Factory Scaling / Notes |
|---|---|---|---|---|
| **TGV Left** (`D10 / B137-10`, Flex Fuel target) | `P40` (`0x000034`) | **`0xFFFF4046`** (`0xFFFF4024 + 34`) | Raw ADC read directly by SSM2 getter | `0.50–4.50 V` → `0–100%` ethanol (verify actual module supply voltage first). |
| **TGV Right** (`D11 / B137-11`, Rail Pressure target) | `P39` (`0x000033`) | **`0xFFFF403A`** (`0xFFFF4024 + 22`) | Raw ADC read directly by SSM2 getter | `0.50–4.50 V` → `101.3–791.0 kPa` abs rail pressure (on S3 C109). |
| **Secondary Air Pressure** (`D9 / B137-9`, retained `14864AA020`) | `P244` (`0x000108`) | **`0xFFFF402E`** (`0xFFFF4024 + 10`) | **`0xFFFF4108`** (both) | `300.0 + 165.0 * V` mmHg (`0x0C00BC`/`0x0C00C0`). Feeds both `P24` & engine baro. |
| **Atmospheric Pressure** (`P24`) | `P24` (`0x000023`) | From `P244` via KAM `0xFFFF2228` | **`0xFFFF6BE8`** / **`0xFFFF6BFC`** | Tracks `P244` (`alpha=0.35` when pump off & timer `0xFFFF2F94 >= 91`). Used for `P25 = P7 - P24`. |
| **Internal Engine Baro** (52 fuel/boost/load callers) | — | From `P244` via KAM `0xFFFF2230` | **`0xFFFF6BE4`** / **`0xFFFF6BF8`** | Slow filter (`alpha=0.004`) toward `P244`, clamped `[400, 800]` mmHg; forced to `760 mmHg` if `P2431`/`P2432`/`P2433`/`P2444`/`P2257` active. |
| **MAP Sensor** | `P7` (`0x00000D`) | **`0xFFFF4040`** | `0xFFFF4300` → **`0xFFFF64B8`** (both) | `-293.0 + 514.2 * V` mmHg (`0x0DF9B0`/`0x0DF9B4` in `AE5R100V`; `0x0DFB4C`/`0x0DFB50` in `AE5R200V`). Replace for 3-bar/4-bar MAP! |
| **Mass Airflow (MAF)** | `P12` (`0x000013`) | `0xFFFF4042` | `0xFFFF40B4` → **`0xFFFF6670`** / **`0xFFFF6684`** | **Speed Density hook point:** `0x004948` (both ROMs!) calls `0x000BE964` via literal pool `0x004994`. |
| **Engine Speed (RPM)** | `P8` (`0x00000E..0F`) | Crank/cam | **`0xFFFF696C`** / **`0xFFFF6980`** | Float RPM. |
| **Coolant Temp (ECT)** | `P2` (`0x000008`) | ADC | **`0xFFFF4144`** (both) | Float °C. |
| **Battery Voltage** | — | `0xFFFF402C` | **`0xFFFF4130`** (both) | `(raw / 65536) * 20.0 V`. |
| **Fuel Pump Duty** (`C33 / B136-33`) | `P47` (`0x00003B`) | — | **`0xFFFF86A0`** (`AE5R100V`) | Duty scalars (`Medium = 66.7%`, `Low = 33.3%`): `0x053B4C`/`0x053B50` (`AE5R100V`), `0x053D08`/`0x053D0C` (`AE5R200V`). |
| **Rear O₂ & AF #3** (`C20 / B136-20`) | `P15` (`0x000018`), `P89` (`0xD0`), `P66` (`0xD1`) | ADC | `P15`: `0xFFFF4400`<br>`AF Corr #3`: `0xFFFF7CBC` / `0xFFFF7CD0`<br>`AF Learn #3`: `0xFFFF3248` (`AE5R100V`) | Rear O₂ feeds `AF #3` fuel trim on EJ257; disable `AF #3` trim or restore rear O₂ sensor. |

---

## 3. Speed Density / Custom Feature Hook Architecture

1. **Speed Density MAF Replacement Hook (`0x004948` — identical in `AE5R100V` & `AE5R200V`):**
   - Factory code at `0x004944..0x004958` loads `r3 = [0x004994]` (`0x000BE964`, 2D table lookup), `r4 = [0x004990]` (MAF descriptor), executes `jsr @r3`, and stores `fr0` (airflow in `g/s`) directly to `0xFFFF40B4`.
   - Redirecting `[0x004994]` to a Speed Density subroutine placed in free flash (`0x0B6348` / `0x0B6504` or `0x0F079C` / `0x0F0938`) computes `MAF_sd = k * VE(RPM, MAP) * MAP * RPM / (IAT + 273.15)` using live `MAP` (`0xFFFF64B8`), `RPM` (`0xFFFF696C`/`0xFFFF6980`), and `IAT`, feeding the rest of the ECU natively (`g/rev` load, fueling, ignition, AVCS, boost) with zero MAF sensor required.
2. **Flex Fuel (`D10` → `0xFFFF4046`) & Fuel Rail Pressure (`D11` → `0xFFFF403A`):**
   - Both raw 16-bit ADC values are continuously refreshed by the SH7058 ADC ISR even with TGV DTCs disabled.
   - Custom code in free flash can convert `0xFFFF4046` → ethanol % (`0.5–4.5 V` = `0–100%`) to blend injector scalar/stoich, timing, and boost target, and convert `0xFFFF403A` → absolute rail pressure (`kPa`) to compute `P_diff = P_rail_abs - MAP_kPa` for differential fuel-pressure compensation and low-pressure boost/rev safety cut.
3. **4-Bar / `>255 kPa` MAP Scaling:**
   - Update `mapSensorMultiplier` (`0x0DF9B0` / `0x0DFB4C`) and `mapSensorOffset` (`0x0DF9B4` / `0x0DFB50`) in Atlas-STI (now exposed in `/sti/catalog.json`), plus raise MAP CEL limits (`0x0DF886`/`0x0DF888` in `AE5R100V`). Note: standard 1-byte SSM2 `P7` caps at `255 kPa`, while internal float `0xFFFF64B8` has no `255 kPa` ceiling (log `0xFFFF64B8` directly via 4-byte SSM2 RAM read for high boost!).

---

## 4. Verified DTC Enable Switch Table (All 4 Revisions)

The DTC setter (`0x0AB724` in `AE5R100V`, `0x0AB8E0` in `AE5R200V`) checks `sw_base[dtc_idx] == 1` before setting any fault bit. All switches below are now integrated into Atlas-STI's `/sti/catalog.json` (value `1` = enabled, `0` = disabled):

| DTC | Subsystem / Note | `AE5L500V` | `AE5L700V` | `AE5R100V` | `AE5R200V` |
|---|---|---|---|---|---|
| `P0410` | Secondary Air Pump System | `0x09E49D` | `0x09E6A5` | `0x0ED771` | `0x0ED90D` |
| `P0411` | Secondary Air Incorrect Flow | `0x09E49C` | `0x09E6A4` | `0x0ED770` | `0x0ED90C` |
| `P0413` | Secondary Air Pump A Open | `0x09E4A1` | `0x09E6A9` | `0x0ED775` | `0x0ED911` |
| `P0414` | Secondary Air Pump A Shorted | `0x09E4A3` | `0x09E6AB` | `0x0ED777` | `0x0ED913` |
| `P0416` | Secondary Air Pump B Open | `0x09E4AC` | `0x09E6B4` | `0x0ED780` | `0x0ED91C` |
| `P0417` | Secondary Air Pump B Shorted | `0x09E4AB` | `0x09E6B3` | `0x0ED77F` | `0x0ED91B` |
| `P1410` | Secondary Air Valve Stuck Open | `0x09E4A6` | `0x09E6AE` | `0x0ED77A` | `0x0ED916` |
| `P2440` | Secondary Air Valve 1 Stuck Open | `0x09E4AA` | `0x09E6B2` | `0x0ED77E` | `0x0ED91A` |
| `P2441` | Secondary Air Valve 1 Stuck Closed | `0x09E4A9` | `0x09E6B1` | `0x0ED77D` | `0x0ED919` |
| `P2442` | Secondary Air Valve 2 Stuck Open | `0x09E4A8` | `0x09E6B0` | `0x0ED77C` | `0x0ED918` |
| `P2443` | Secondary Air Valve 2 Stuck Closed | `0x09E4A7` | `0x09E6AF` | `0x0ED77B` | `0x0ED917` |
| `P2444` | Secondary Air Pump 1 Stuck On *(triggers `0xFFFF9C7D`)* | `0x09E49B` | `0x09E6A3` | `0x0ED76F` | `0x0ED90B` |
| `P2257` | Air System Control A Low *(**triggers `0xFFFF9C7D` baro lock!**)* | `0x09E4EF` | `0x09E6F7` | `0x0ED7C9` | `0x0ED965` |
| `P2258` | Air System Control A High | `0x09E4F0` | `0x09E6F8` | `0x0ED7CA` | `0x0ED966` |
| `P2431` | Sec Air Pressure Range/Perf *(triggers `0xFFFF9C7D`)* | `0x09E49E` | `0x09E6A6` | `0x0ED772` | `0x0ED90E` |
| `P2432` | Sec Air Pressure Low *(**KEEP ON** for `14864AA020` failsafe!)* | `0x09E4A0` | `0x09E6A8` | `0x0ED774` | `0x0ED910` |
| `P2433` | Sec Air Pressure High *(**KEEP ON** for `14864AA020` failsafe!)* | `0x09E49F` | `0x09E6A7` | `0x0ED773` | `0x0ED90F` |
| `P2004`–`P2022` | TGV Runner 1/2 Stuck, Motor, & Position Sensors (12 codes) | `0x09E48E`..`0x09E49A` | `0x09E696`..`0x09E6A2` | `0x0ED762`..`0x0ED76E` | `0x0ED8FE`..`0x0ED90A` |
| `P0037`/`P0038`/`P0137`/`P0138`/`P0140`/`P0141`/`P0420` | Rear O₂ Heater, Voltage, & Catalyst | `0x09E44A`..`0x09E4A2` | `0x09E652`..`0x09E6AA` | `0x0ED71E`..`0x0ED776` | `0x0ED8BA`..`0x0ED912` |
| `P0102`/`P0103` | MAF Sensor Low / High *(for Speed Density)* | `0x09E433`/`0x09E434` | `0x09E63B`/`0x09E63C` | `0x0ED707`/`0x0ED708` | `0x0ED8A3`/`0x0ED8A4` |

---

## 5. SH7058 CAN Flashing Path (Practical Recommendation)

1. **Why raw SSM2 `0xA0` cannot flash or dump stock SH7058 runtime:**
   - Stock Subaru Denso SH7058 firmware blocks unprivileged `0xA0` flash reads and has no direct flash-write service in normal runtime.
   - Standard Subaru 32-bit CAN flashing (`0x7E0 → 0x7E8`, 500 kbps) requires entering the Denso bootloader (`0x10`), completing Subaru Denso seed-key security access (`0x27`), uploading an SH7058 RAM flash kernel (`0x34`/`0x36`), and streaming sector erase + block write + CRC verify commands through that RAM kernel.
2. **Safest path for your car's single paired 2015 ECU:**
   - **Use FastECU (open-source) or EcuFlash with a Tactrix OpenPort 2.0 (J2534)** for the actual 1 MiB read/backup and flash writes—the `subaru_denso_sh7058_can` RAM kernel is already battle-tested on thousands of 2008–2021 STIs, and Atlas-STI exports checksum-verified 1 MiB `.bin`/`.hex` ROMs (`StiChecksum` updates all 12 checksum blocks automatically) ready to flash directly!
   - **Use OBDX Pro VX + Atlas-STI** for read-only calibration ID, SSM2 high-speed CAN logging, TGV `D10`/`D11` input checks, and Engine-off pressure checks.
   - **Do NOT run an untested first-draft OBDX Pro VX flash writer on the car's only paired ECU.** If we later add OBDX Pro VX SH7058 kernel flashing to Atlas-STI, validate it end-to-end on a cheap spare junkyard/bench SH7058 ECU first.
