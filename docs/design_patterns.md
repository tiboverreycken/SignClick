# Patterns
- Observer
Subject: .../logicLayer/companyLogic/LoggableSubject.java
Observer base: .../logicLayer/companyLogic/logs/PluginLogs.java
Registration/use: .../logicLayer/companyLogic/Company.java (adds multiple observers)

- State (stateful behavior switching)
.../menus/company/product/craftMenu/CraftState.java
Concrete states: CraftStateCraftingTable, CraftStateFurnace
Context switching state: ProductCraftMenu (toggles state at slot 42)

- Factory / Simple Factory
.../logicLayer/companyLogic/producible/ProductFactory.java
.../utils/ItemFactory.java
Also factory-style deserialization switch in .../utils/Serializers/PolicySerializer.java

- Proxy (including virtual proxy)
.../logicLayer/companyLogic/CompanyRef.java delegates to CompanyI and lazy-resolves by stock name.
DB-backed collection proxies: InternalListWrapper, InternalMapWrapper.

- Strategy
Storage backend strategy via StorageProvider interface with JsonProvider / EbeanProvider, selected at runtime in SignClick.java.

- Adapter / Wrapper
.../dependenciesHandling/EssentialsWrapper.java adapts Essentials API access for plugin usage.
CompanyOwnerManagerAdapterFactory also uses adapter/decorator-style wrapping of Gson delegate type adapters.

- Singleton
.../utils/statefulSQL/DatabaseSingleton.java
.../logicLayer/companyLogic/patent/Auction.java
.../logicLayer/companyLogic/producible/LicenseSingleton.java
.../utils/PermissionsSingleton.java
.../versionCompatibility/VersionDetection.java