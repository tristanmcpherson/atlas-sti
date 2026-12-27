#ifndef ATLASMOD_PROFILE_AE5R200V_H
#define ATLASMOD_PROFILE_AE5R200V_H

/* Verified AE5R200V (2015 USDM WRX STI Rev 2) SH7058 Addresses */
#define OEM_FN_2D_LOOKUP      0x000BE964u
#define OEM_FN_3D_LOOKUP      0x000BEA18u
#define OEM_FN_CLAMP          0x000BE6A0u

/* Verified OEM CAN SSM2 0xB8 Service & Transport Helpers (disassembled from 0x0A946C) */
#define OEM_FN_CAN_B8_ORIG    0x000A946Cu
#define OEM_FN_CAN_RX         0x000A9BE6u
#define OEM_FN_CAN_NRC        0x000A74BEu
#define OEM_FN_CAN_TX_COPY    0x000A9B82u
#define OEM_FN_CAN_TX_SEND    0x000A9652u
#define OEM_RAM_CAN_TX_LEN    0xFFFFBAF0u
#define OEM_CAN_TX_TRAILER    0x000EE9F0u

/* Verified AE5R200V OEM Table Descriptors (extracted from 200V callers) */
#define OEM_DESC_MAF          0x000E8F28u
#define OEM_DESC_WG_START     0x000E37D4u
#define OEM_DESC_WG_MAX       0x000E37B8u
#define OEM_DESC_BOOST_TGT    0x000E37F0u
#define OEM_DESC_TIMING_CRS   0x000E7C78u
#define OEM_DESC_TIMING_PWR   0x000E7C94u
#define OEM_DESC_FUEL_POL1    0x000E6F84u
#define OEM_DESC_FUEL_POL2    0x000E6FA0u
#define OEM_DESC_FUEL_POL3    0x000E6FBCu
#define OEM_DESC_FUEL_POL4    0x000E6FD8u
#define OEM_DESC_FUEL_POL5    0x000E6FF4u
#define OEM_DESC_FUEL_POL6    0x000E7010u
#define OEM_DESC_CRANK_A      0x000E61E0u
#define OEM_DESC_CRANK_B      0x000E61F4u
#define OEM_DESC_CRANK_C      0x000E6208u
#define OEM_DESC_CRANK_D      0x000E621Cu /* 6th OEM cranking descriptor (Astra M-Crank fix) */
#define OEM_DESC_CRANK_E      0x000E6230u
#define OEM_DESC_CRANK_F      0x000E6244u
#define OEM_DESC_TIPIN_A      0x000E6B0Cu /* Base Tip-In A (excludes 0xE6B34/0xE6B48/0xE6B68 comps!) */
#define OEM_DESC_TIPIN_B      0x000E6B20u /* Base Tip-In B */
#define OEM_DESC_THROTTLE_CRS 0x000E8C0Cu
#define OEM_DESC_THROTTLE_PWR 0x000E8C28u
#define OEM_DESC_THROTTLE_MAX 0x000E8C44u
#define OEM_DESC_AVCS_IN_CRS  0x000E9480u
#define OEM_DESC_AVCS_IN_PWR  0x000E949Cu
#define OEM_DESC_AVCS_EX_CRS  0x000E9544u
#define OEM_DESC_AVCS_EX_PWR  0x000E9560u
#define OEM_DESC_TIMING_CYL_A 0x000E7F34u
#define OEM_DESC_TIMING_CYL_B 0x000E7F50u
#define OEM_DESC_TIMING_CYL_C 0x000E7F6Cu
#define OEM_DESC_TIMING_CYL_D 0x000E7F88u

/* Verified AE5R200V Live RAM Addresses */
#define OEM_RAM_RPM           0xFFFF6980u
#define OEM_RAM_MAP_MMHG      0xFFFF64B8u
#define OEM_RAM_BARO_MMHG     0xFFFF6BF8u
#define OEM_RAM_IAT_C         0xFFFF4128u
#define OEM_RAM_VBATT         0xFFFF4130u /* float V (verified identical on 100V & 200V) */
#define OEM_RAM_ECT_C         0xFFFF4144u
#define OEM_RAM_VSS_KPH       0xFFFF695Cu
#define OEM_RAM_THROTTLE_DEG  0xFFFF6580u /* float 0..84 deg */
#define OEM_RAM_PEDAL_PCT     0xFFFF679Cu
#define OEM_RAM_LOAD_GREV     0xFFFF66B8u
#define OEM_RAM_FBKC_DEG      0xFFFF8550u /* float deg (Feedback Knock Correction) */
#define OEM_RAM_FLKC_DEG      0xFFFF85ECu /* float deg (Fine Learning Knock Correction) */
#define OEM_RAM_IAM           0xFFFF32F8u
#define OEM_RAM_KNOCK_SUM_C1  0xFFFF850Du /* uint8_t Knock Sum Cylinder 1 */
#define OEM_RAM_KNOCK_SUM_C2  0xFFFF850Eu /* uint8_t Knock Sum Cylinder 2 */
#define OEM_RAM_KNOCK_SUM_C3  0xFFFF850Fu /* uint8_t Knock Sum Cylinder 3 */
#define OEM_RAM_KNOCK_SUM_C4  0xFFFF8510u /* uint8_t Knock Sum Cylinder 4 */
#define OEM_RAM_REAR_O2_V     0xFFFF4400u
#define OEM_RAM_ADC_TGV_L     0xFFFF4046u
#define OEM_RAM_ADC_TGV_R     0xFFFF403Au
#define OEM_RAM_ADC_SEC_AIR   0xFFFF402Eu
#define OEM_RAM_GEAR          0xFFFF6B66u /* uint8_t Calculated Gear (1..6) */

/* Verified AE5R200V OEM Switches */
#define OEM_RAM_SW_CLUTCH     0xFFFF692Eu /* uint8_t 0/1 */
#define OEM_RAM_SW_BRAKE      0xFFFF6200u /* uint8_t 0/1 */
#define OEM_RAM_SW_NEUTRAL    0xFFFF690Au /* uint8_t 0/1 */
#define OEM_RAM_SW_DEFOGGER   0xFFFF6926u /* uint8_t 0/1 */
#define OEM_RAM_SW_CRUISE_SET 0xFFFF61FEu /* uint8_t 0/1 */
#define OEM_RAM_SW_CRUISE_RES 0xFFFF61FFu /* uint8_t 0/1 */
#define OEM_RAM_SI_DRIVE      0xFFFF5E61u /* uint8_t OEM: 1=Sport, 2=Sport Sharp, 3=Intelligent */
#define OEM_RAM_FUEL_CUT_FLAG 0xFFFF807Cu /* uint8_t OEM hard fuel-cut flag (200V counterpart) */

/* Verified AE5R200V Pre-RTOS Once-Per-Reset Startup Hook & Per-Cylinder Fuel-Cut Getters (C1 & H1 fix!) */
#define OEM_FN_BOOT_INIT_ORIG 0x0000ADC4u /* Once-per-reset startup task 0x00DE88 literal [0x00DFA0] */
#define OEM_FN_FCUT_C1        0x00032390u /* Cyl 1 cut query [0x045164] */
#define OEM_FN_FCUT_C2        0x0003239Cu /* Cyl 2 cut query [0x045168] */
#define OEM_FN_FCUT_C3        0x000323A8u /* Cyl 3 cut query [0x04516C] */
#define OEM_FN_FCUT_C4        0x000323B4u /* Cyl 4 cut query [0x045170] */
#define OEM_RAM_FCUT_MASK     0xFFFF8114u /* uint16_t central fuel-cut bitmask (0xFFFF = OEM global cut) */
#define OEM_RAM_FCUT_DELTA    0x00000014u /* AE5R200V +0x14 RAM shift for 0x045000 fuel-cut flags (H-05) */

/* Verified AE5R200V Return Addresses (PR) inside 0x037820 for 4 intermediate vs 4 final IPW clamps (M-01) */
#define OEM_PR_INTERM_IPW_MIN 0x000378E2u
#define OEM_PR_INTERM_IPW_MAX 0x00037920u

/* Verified OEM Periodic HCAN-II TX Dispatcher & Outbound Frame Buffers (identical in 100V & 200V) */
#define OEM_FN_CAN_TX_IDX     0x0001911Eu
#define OEM_RAM_CAN_BUF_140   0xFFFF5D32u /* 8B: 100 Hz Tach [2..3], odd parity [7] bit 7 */
#define OEM_RAM_CAN_BUF_144   0xFFFF5D4Au /* 8B: 50 Hz  MIL [6] bit 4, odd parity [1] bit 0 */
#define OEM_RAM_CAN_BUF_360   0xFFFF5D52u /* 8B: 20 Hz  MFD Boost [4], no parity */
#define OEM_RAM_CAN_BUF_361   0xFFFF5D5Au /* 8B: 20 Hz  Gear/Arrow [0], Baro [3], odd parity [1] bit 4 */

#endif /* ATLASMOD_PROFILE_AE5R200V_H */
