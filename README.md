# Atlas
Atlas is a free, open-source ECU calibration application made for reverse-engineering and recalibrating modern vehicles. This project started as an effort to better understand the behavior of the 2022 WRX ECU but has since pivoted to adopt a broader feature set that encourages vendor-independent ECU development. There is a lack of free and maintained tooling for software engineers and auto enthusiasts to gain access to their modern ECUs (Renesas, NXP, etc. from vendors such as Denso). Atlas aims to provide an end-to-end solution for both reverse engineers and tuners writing new calibrations for vehicles.

![Atlas 2024.1](https://github.com/atlas-tuning/atlas/blob/main/java/screenshots/atlas.png?raw=true "Atlas 2024.1 running on MacOS")

### WARNING!
With regard to Atlas, there are some disclaimers that must be stated, and therefore these are a couple warnings you should heed:
* Messing with your ECU is dangerous. You can "brick"/permenantly ruin an ECU by improperly instructing it to perform routines, etc. -- anything you do with Atlas is done at your own risk.
* In many cases, ECU access can lead to expose calibrations to regulated systems such as emissions-related features of a vehicle. This project will not provide definitions to recalibrate any legally regulated systems (TGV, EGR, P0420, etc.). I assume that you will use Atlas in a legal manner that abides by all laws local to you regarding these systems and their regulated calibration.

### Get Involved
Atlas is in active development. If you're interested in getting involved in the effort to make ECU reverse engineering and recalibrating modern vehicles free and accessible, consider dropping by the Atlas Discord server.

* Discord: https://discord.gg/XVVm3DhJPd

### Features
* Complete tuning suite that enables ECU research to lead to your first full recalibration.
* Strong emphasis on multiplatform support for Windows, MacOS (incl. M-series), and Linux via Java and open-source libraries.
* Supports the Tactrix OpenPort 2.0 via direct serial/COM connection with the driver written natively into Atlas.
* 2D and 3D OpenGL visualizations for guages, tables, etc.
* A 1-2 dimension table editor with common arithmetic functions for quickly editing calibrations.
* Live table definition interface to manage project tables and help you define tables more quickly.
* Value scaling configuration UI to rapidly create new scaling operations as they are identified within ECU logic.
* Customizable memory parameters to notate memory offsets in ECU RAM that correspond to specific metrics (RPM, etc.)
* Gauges and data logger to diagnose calibrations and project configuration with CSV export capability.
* Composite project system that contains all of your calibrations and ECU configuration in a single file.
* And more!

### Support
#### Supported Hardware: J2534 (CAN)
At this time, only the Tactrix OpenPort 2.0 is supported. Support exists for Windows, MacOS, and Linux.

#### Supported Vehicles
At this time, only the 2022 WRX MT is supported.

More vehicles are planned:
* 2023-2024 WRX MT
* Toyota NXP-based ECUs
* Acura NXP-based ECUs
