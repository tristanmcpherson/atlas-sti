#ifndef ATLASMOD_PROFILE_AE5R100V_H
#define ATLASMOD_PROFILE_AE5R100V_H

/* Verified AE5R100V (2015 USDM WRX STI, ECU ID 8B12784007) SH7058 Addresses */
#define OEM_FN_2D_LOOKUP      0x000BE964u
#define OEM_FN_3D_LOOKUP      0x000BEA18u
#define OEM_FN_CLAMP          0x000BE6A0u

/* Verified OEM CAN SSM2 0xB8 Service & Transport Helpers (disassembled from 0x0A92B0) */
#define OEM_FN_CAN_B8_ORIG    0x000A92B0u
#define OEM_FN_CAN_RX         0x000A9A2Au
#define OEM_FN_CAN_NRC        0x000A7302u
#define OEM_FN_CAN_TX_COPY    0x000A99C6u
#define OEM_FN_CAN_TX_SEND    0x000A9496u
#define OEM_RAM_CAN_TX_LEN    0xFFFFBADCu
#define OEM_CAN_TX_TRAILER    0x000EE854u

/* Verified OEM Table Descriptors (strictly whitelisted per hook literal) */
#define OEM_DESC_MAF          0x000E8D8Cu
#define OEM_DESC_WG_START     0x000E3638u
#define OEM_DESC_WG_MAX       0x000E361Cu
#define OEM_DESC_BOOST_TGT    0x000E3654u
#define OEM_DESC_TIMING_CRS   0x000E7ADCu
#define OEM_DESC_TIMING_PWR   0x000E7AF8u
#define OEM_DESC_FUEL_POL1    0x000E6DE8u
#define OEM_DESC_FUEL_POL2    0x000E6E04u
#define OEM_DESC_FUEL_POL3    0x000E6E20u
#define OEM_DESC_FUEL_POL4    0x000E6E3Cu
#define OEM_DESC_FUEL_POL5    0x000E6E58u
#define OEM_DESC_FUEL_POL6    0x000E6E74u
#define OEM_DESC_CRANK_A      0x000E6044u
#define OEM_DESC_CRANK_B      0x000E6058u
#define OEM_DESC_CRANK_C      0x000E606Cu
#define OEM_DESC_CRANK_D      0x000E6080u /* 6th OEM cranking descriptor (Astra M-Crank fix) */
#define OEM_DESC_CRANK_E      0x000E6094u
#define OEM_DESC_CRANK_F      0x000E60A8u
#define OEM_DESC_TIPIN_A      0x000E6970u /* Base Tip-In A (excludes 0xE6998/0xE69AC/0xE69CC comps!) */
#define OEM_DESC_TIPIN_B      0x000E6984u /* Base Tip-In B */
#define OEM_DESC_THROTTLE_CRS 0x000E8A70u
#define OEM_DESC_THROTTLE_PWR 0x000E8A8Cu
#define OEM_DESC_THROTTLE_MAX 0x000E8AA8u
#define OEM_DESC_AVCS_IN_CRS  0x000E92E4u
#define OEM_DESC_AVCS_IN_PWR  0x000E9300u
#define OEM_DESC_AVCS_EX_CRS  0x000E93A8u
#define OEM_DESC_AVCS_EX_PWR  0x000E93C4u
#define OEM_DESC_TIMING_CYL_A 0x000E7D98u
#define OEM_DESC_TIMING_CYL_B 0x000E7DB4u
#define OEM_DESC_TIMING_CYL_C 0x000E7DD0u
#define OEM_DESC_TIMING_CYL_D 0x000E7DECu

/* Verified OEM Live RAM Addresses (cross-checked against OEM getters & logger_STD_EN_v290.xml) */
#define OEM_RAM_RPM           0xFFFF696Cu /* float RPM */
#define OEM_RAM_MAP_MMHG      0xFFFF64B8u /* float mmHg abs */
#define OEM_RAM_BARO_MMHG     0xFFFF6BE4u /* float mmHg */
#define OEM_RAM_IAT_C         0xFFFF4128u /* float deg C */
#define OEM_RAM_VBATT         0xFFFF4130u /* float V (verified at 0x005940 & 0x037846) */
#define OEM_RAM_ECT_C         0xFFFF4144u /* float deg C */
#define OEM_RAM_VSS_KPH       0xFFFF6948u /* float km/h */
#define OEM_RAM_THROTTLE_DEG  0xFFFF6580u /* float 0..84 deg (E38: pct = x / 0.84) */
#define OEM_RAM_PEDAL_PCT     0xFFFF6788u /* float 0..100 % */
#define OEM_RAM_LOAD_GREV     0xFFFF66A4u /* float g/rev */
#define OEM_RAM_FBKC_DEG      0xFFFF853Cu /* float deg (E39 Feedback Knock Correction) */
#define OEM_RAM_FLKC_DEG      0xFFFF85D8u /* float deg (E41 Fine Learning Knock Correction) */
#define OEM_RAM_IAM           0xFFFF32F8u /* float 0..1 (E31 IAM) */
#define OEM_RAM_KNOCK_SUM_C1  0xFFFF84F9u /* uint8_t E165 Knock Sum Cylinder 1 */
#define OEM_RAM_KNOCK_SUM_C2  0xFFFF84FAu /* uint8_t E166 Knock Sum Cylinder 2 */
#define OEM_RAM_KNOCK_SUM_C3  0xFFFF84FBu /* uint8_t E167 Knock Sum Cylinder 3 */
#define OEM_RAM_KNOCK_SUM_C4  0xFFFF84FCu /* uint8_t E168 Knock Sum Cylinder 4 */
#define OEM_RAM_REAR_O2_V     0xFFFF4400u /* float V */
#define OEM_RAM_ADC_TGV_L     0xFFFF4046u /* uint16_t raw ADC */
#define OEM_RAM_ADC_TGV_R     0xFFFF403Au /* uint16_t raw ADC */
#define OEM_RAM_ADC_SEC_AIR   0xFFFF402Eu /* uint16_t raw ADC */
#define OEM_RAM_GEAR          0xFFFF6B52u /* uint8_t E59 Calculated Gear (1..6) */

/* Verified OEM Switches (disassembled from getters 0x66A28, 0x6746C, 0x6754A) */
#define OEM_RAM_SW_CLUTCH     0xFFFF691Au /* uint8_t 0/1 */
#define OEM_RAM_SW_BRAKE      0xFFFF6200u /* uint8_t 0/1 */
#define OEM_RAM_SW_NEUTRAL    0xFFFF68F6u /* uint8_t 0/1 */
#define OEM_RAM_SW_DEFOGGER   0xFFFF6912u /* uint8_t 0/1 */
#define OEM_RAM_SW_CRUISE_SET 0xFFFF61FEu /* uint8_t 0/1 */
#define OEM_RAM_SW_CRUISE_RES 0xFFFF61FFu /* uint8_t 0/1 */
#define OEM_RAM_SI_DRIVE      0xFFFF5E61u /* uint8_t OEM: 1=Sport, 2=Sport Sharp, 3=Intelligent */
#define OEM_RAM_FUEL_CUT_FLAG 0xFFFF8068u /* uint8_t OEM hard fuel-cut flag (checked at 0x437FE) */

/* Verified OEM Pre-RTOS Once-Per-Reset Startup Hook & Per-Cylinder Fuel-Cut Getters (C1 & H1 fix!) */
#define OEM_FN_BOOT_INIT_ORIG 0x0000ADC4u /* Once-per-reset startup task 0x00DE88 literal [0x00DFA0] */
#define OEM_FN_FCUT_C1        0x000321D4u /* Cyl 1 cut query [0x044FA8] */
#define OEM_FN_FCUT_C2        0x000321E0u /* Cyl 2 cut query [0x044FAC] */
#define OEM_FN_FCUT_C3        0x000321ECu /* Cyl 3 cut query [0x044FB0] */
#define OEM_FN_FCUT_C4        0x000321F8u /* Cyl 4 cut query [0x044FB4] */
#define OEM_RAM_FCUT_MASK     0xFFFF8100u /* uint16_t central fuel-cut bitmask (0xFFFF = OEM global cut) */
#define OEM_RAM_FCUT_DELTA    0x00000000u /* AE5R100V base offset for 0x044E44 fuel-cut RAM flags (H-05) */

/* Verified AE5R100V Return Addresses (PR) inside 0x037664 for 4 intermediate vs 4 final IPW clamps (M-01) */
#define OEM_PR_INTERM_IPW_MIN 0x00037726u
#define OEM_PR_INTERM_IPW_MAX 0x00037764u

/* Verified OEM Periodic HCAN-II TX Dispatcher & Outbound Frame Buffers (identical in 100V & 200V) */
#define OEM_FN_CAN_TX_IDX     0x0001911Eu
#define OEM_RAM_CAN_BUF_140   0xFFFF5D32u /* 8B: 100 Hz Tach [2..3], odd parity [7] bit 7 */
#define OEM_RAM_CAN_BUF_144   0xFFFF5D4Au /* 8B: 50 Hz  MIL [6] bit 4, odd parity [1] bit 0 */
#define OEM_RAM_CAN_BUF_360   0xFFFF5D52u /* 8B: 20 Hz  MFD Boost [4], no parity */
#define OEM_RAM_CAN_BUF_361   0xFFFF5D5Au /* 8B: 20 Hz  Gear/Arrow [0], Baro [3], odd parity [1] bit 4 */

#endif /* ATLASMOD_PROFILE_AE5R100V_H */
