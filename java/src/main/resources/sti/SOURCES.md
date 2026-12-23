# USDM STI evidence and boundaries

[The catalog](catalog.json) separates units and scales from the locations and dimensions of each revision. Offsets are decimal byte positions in an unpacked 1 MiB image. The full NUL-terminated identifier at 0x2004 selects one record. The 2021 image uses AE5Z800A00G, although the upstream filename and XML use AE5Z800A. The importer checks the full 11 characters. It never falls back to an ID prefix or year.

## Inputs

- [Public reference images](https://github.com/MattPerser/SubaruRoms/tree/256cba711959ea705ec6639fbe2b71e8bebf10df/USDM/STI) are community files. Git blob IDs and the published SHA-256 entries where available were checked. The catalog contains a SHA-256 for every reference, including those whose content could not be independently authenticated as stock.
- [TD-D/SubaruDefs Alpha](https://github.com/TD-D/SubaruDefs/tree/0b0c0c42acea0d89ffd8b50378ae13ae32b5b43d) provides ECUFlash and RomRaider metadata. The Alpha branch is experimental. Shared XML ancestry makes agreement a consistency test, not independent factory certification.
- The 2013 records retain the layout and units checked against [Merp/SubaruDefs](https://github.com/Merp/SubaruDefs/tree/89a03499398d9492c8ffa01dc8d28fdb0350bf24).
- Subaru [11-163-16](https://static.nhtsa.gov/odi/tsbs/2016/MC-10140507-9999.pdf), [11-201-21](https://static.nhtsa.gov/odi/tsbs/2021/MC-10188163-0001.pdf) and [09-131-25R](https://static.nhtsa.gov/odi/tsbs/2025/MC-11022300-0001.pdf) identify further revisions. An ID without a maps object is for identification only.

## What qualified a map for offline display

* Eight layouts use corresponding community definitions with image-level checks. These are AE5L500V, AE5L700V, AE5Q100V, AE5Q200V, AE5R100V, AE5T110V, AE5T200V and AE5Z800A00G. They require matching calibration and ECU IDs, table descriptors, valid dimensions, finite data and finite increasing axes. A modified image can still satisfy these tests. No claim about its suitability for a vehicle follows.
* Seven layouts with referenceOnly set require the exact reference SHA-256 in addition to structural checks. Their five-byte identity fields are observed markers. Separate labels in the UI identify these as reference comparisons. Matching the same model year or ID cannot unlock another file.
* Every map was checked against its image's big-endian descriptor, including dimensions, axis pointers, data pointer and encoding. X varies fastest. Curves use X. The catalog stores fixed addresses per image. The application never guesses a relocation at runtime.
* For a derived layout, each retained map has the same dimensions, encoding, scaling metadata, axis bytes and cell bytes as a corresponding map from a direct reference. Matching bytes alone cannot identify a map. Table grouping and descriptor positions are also required. Unknown operating modes are not inferred from equal values.

## Specific discrepancies

- AE5Q200V intake AVCS non-cruise uses the RomRaider axes. The ECUFlash copy duplicates the cruise axes and fails the descriptor check.
- AE5T110V boost compensation uses the observed 11-sample intake-temperature curve. The XML default of six does not match. AE5T200V and AE5T300V have a fifth fuel table verified against AE5T110V.
- AE5R200V and AE5T300V use earlier revisions from the same model year, AE5R101V and AE5T201V, as candidates. The matched table locations differ from the candidates by zero or 16 bytes. The AE5R100V and AE5R200V samples have all 7,635 cells and all 56 axis arrays identical despite multiple address changes. The two calibration images as a whole differ.
- AE5W200V, AE5Z120V, AE5Z120W and AE5Z330V were compared against AE5W100V, AE5Z000V, AE5Z111W and AE5Z321V respectively. Candidate positions use only exact or 16-byte-shifted groups verified in the target. The subset with independently matched table contents is retained. AE5Z000V carries inconsistent model-year information and is not used to identify a car.
- AE5Z510V00G was compared against the layout of AE5Z800A00G. Idle A/B differ from the 2021 sample and match the earlier 2015 sample. The 2019 Sport and Sport Sharp axes differ and those maps were excluded.
- The 2018 Type RA has different boost, wastegate and airflow data from the regular 2018 STI. The two IDs are separate. Fuel maps are numbered by physical address within the revision, so numbering can have gaps. Mode labels and actual runtime selection remain unverified.

## Interpretation

* All fields are big-endian. Axes are float32. The X index varies fastest.
  Curves use X for their only axis. Temperature axes store degrees Celsius.
* Compute `v = raw * scale + offset`. For fuel maps, use `numerator / v` to
  estimate gasoline AFR assuming 14.7 at stoichiometry. Actual AFR can differ.
  The sources assign different mode names across versions, so the five maps
  are numbered in ascending address order within each image.
* Boost uses a fixed 760 mmHg reference. Requested torque uses the ECU's own
  scale. For example, Sport at 100% pedal and 4,400 RPM reads 55,076 raw,
  or 430.28125 ECU units, in both 2013 samples.

## 2013 & 2015 expanded table catalog (86 tables / 9,521 cells)

* The four 2013 and 2015 USDM STI revisions (`AE5L500V`, `AE5L700V`, `AE5R100V`, `AE5R200V`) expand the original 31-map comparison set with 39 additional descriptor-verified 2D/3D maps and 16 0-axis float scalars (86 total, 9,521 cells each), cross-checked against `TD-D/SubaruDefs` `32BITBASE.xml` and per-revision ECUFlash XMLs.
* `Injector latency` and `Ignition dwell` use `descriptorKind: 0` with big-endian `USHORT` cell data as observed in all four SH7058 ROM descriptors.
* `Engine load compensation (cruise / non-cruise)` X-axes store absolute manifold pressure in mmHg and apply `(raw * 0.01933677) - 14.6959452` (`psirelativesealevel`).
* `Min primary base enrichment 1 (cruise / non-cruise)` X-axes store Coolant Temperature (°C, `-40..110`) and Y-axes store Engine Load (`g/rev`).
* 0-axis float scalars have no ROM table descriptor; their addresses and stock values were matched against `SubaruDefs` XML definitions and cross-verified across `AE5L500V`, `AE5L700V`, `AE5R100V`, and `AE5R200V` (for `AE5R200V`, matching identical stock values across all 16 scalars).
* **SH7058 checksum table (`0x0FFB80..0x0FFC4F`):** All 15 cataloged 2013–2021 USDM STI reference images share the exact same 12 active `(start, end, fix)` ranges (`0x002000..0x0FFAF7` plus 11 calibration blocks), 5 empty `(0, 0, 0x5AA5A55A)` slots, and `0xFFFFFFFF` terminator at `0x0FFC4C`.
* **SSM2 Extended RAM channels:** `AE5L500V` (`8A12784007`), `AE5L700V` (`8A12787107`), and `AE5R100V` (`8B12784007`) addresses come directly from RomRaider `logger_STD_EN_v290.xml`. `AE5R200V` (`8B12787107`) is not listed in `logger_STD_EN_v290.xml`; its 5 addresses (`0xFF6BD9`, `0xFF6BD7`, `0xFF6BDA`, `0xFF6BCD`, `0xFF6BC8`) were derived from 112/112 unanimous SH7058 `mov.l` literal-pool instruction cross-references showing a uniform `+0x14` struct displacement from `AE5R100V` and should be confirmed on live/bench hardware.
