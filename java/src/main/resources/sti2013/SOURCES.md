# 2013 USDM STI 6MT map data

These 31 maps cover two 1 MiB SH7058 ROM layouts. Read the eight ASCII bytes at
`0x2004` to select the layout. Addresses are decimal byte offsets in the raw image.

| Calibration | ECU ID | Offset field | Sample SHA-256 |
|---|---|---|---|
| AE5L500V | 8A12784007 | addr500 | `9569e881af3ce82f3c73c1bb1dce0009e02da4af5112a995674a0248197a05c4` |
| AE5L700V | 8A12787107 | addr700 | `67bce408ab5bbd8ab216029b1e73b06bd0760d6ffd07e8b6d4b1a099e7fbbce3` |

I checked the offsets and dimensions against the [ECUFlash](https://github.com/Merp/SubaruDefs/tree/89a03499398d9492c8ffa01dc8d28fdb0350bf24/ECUFlash/subaru%20standard/Impreza%20STi)
and [RomRaider](https://github.com/Merp/SubaruDefs/tree/89a03499398d9492c8ffa01dc8d28fdb0350bf24/RomRaider/ecu)
files in Merp/SubaruDefs (Alpha). They share a source. The [32-bit base](https://github.com/Merp/SubaruDefs/blob/89a03499398d9492c8ffa01dc8d28fdb0350bf24/ECUFlash/subaru%20standard/Bases/32BITBASE.xml)
supplies default dimensions and conversions. This catalog uses original labels and
selected numeric facts. The upstream XML and ROM images are excluded.

In both [reference images](https://github.com/MattPerser/SubaruRoms/tree/256cba711959ea705ec6639fbe2b71e8bebf10df/USDM/STI),
each map's dimensions, axis pointers, cell pointer and storage type matched a
table descriptor in the image. All axes were finite and strictly increasing.
These checks establish layout consistency. They cannot confirm which tables
the ECU uses in a given operating mode or whether a modified ROM retains that layout.

* All fields are big-endian. Axes are float32. The X index varies fastest.
  Curves use X for their only axis. Temperature axes store degrees Celsius.
* Compute `v = raw * scale + offset`. For fuel maps, use `numerator / v` to
  estimate gasoline AFR assuming 14.7 at stoichiometry. Actual AFR can differ.
  The sources assign different mode names across versions, so the five maps
  are numbered in ascending address order within each image.
* Boost uses a fixed 760 mmHg reference. Requested torque uses the ECU's own
  scale. For example, Sport at 100% pedal and 4,400 RPM reads 55,076 raw,
  or 430.28125 ECU units, in both samples.
