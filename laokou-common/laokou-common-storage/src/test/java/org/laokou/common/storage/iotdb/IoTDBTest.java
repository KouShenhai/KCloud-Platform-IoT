/*
 * Copyright (c) 2022-2026 KCloud-Platform-IoT Author or Authors. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package org.laokou.common.storage.iotdb;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.laokou.common.storage.Table;
import org.laokou.common.storage.model.enums.IoTDBColumnType;
import org.laokou.common.storage.model.enums.StoragePolicy;
import org.laokou.common.storage.model.valueobject.SourceV;
import org.springframework.test.util.ReflectionTestUtils;
import org.mockito.Mockito;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * @author laokou
 */
class IoTDBTest {

	@Test
	void shouldNormalizeEndpointAndDatabasePath() {
		IoTDBConfig config = new IoTDBConfig("localhost", "root", "secret", "root.factory.line1");

		Assertions.assertThat(config.getJdbcUrl()).isEqualTo("jdbc:iotdb://localhost:6667/");
		Assertions.assertThat(config.getDatabasePath()).isEqualTo("root.factory.line1");
		Assertions.assertThat(config.getModel()).isEqualTo(IoTDBConfig.Model.TREE);
	}

	@Test
	void shouldConfigureTableModelWithoutChangingTheDefault() {
		IoTDBConfig config = new IoTDBConfig("localhost", "root", "secret", "factory", IoTDBConfig.Model.TABLE);

		Assertions.assertThat(config.getJdbcUrl()).isEqualTo("jdbc:iotdb://localhost:6667?sql_dialect=table");
		Assertions.assertThat(config.getModel()).isEqualTo(IoTDBConfig.Model.TABLE);
		Assertions.assertThat(new Table.Column().getRole()).isEqualTo(Table.Column.Role.FIELD);
		Assertions.assertThat(StoragePolicy.getByCode("table_model")).isEqualTo(StoragePolicy.TABLE_MODEL);
	}

	@Test
	void shouldRejectInvalidEndpointAndDatabaseName() {
		Assertions.assertThatThrownBy(() -> new IoTDBConfig("localhost:66666", "root", "secret", "factory"))
			.isInstanceOf(IllegalArgumentException.class);
		Assertions.assertThatThrownBy(() -> new IoTDBConfig("localhost:6667?user=root", "root", "secret", "factory"))
			.isInstanceOf(IllegalArgumentException.class);
		Assertions.assertThatThrownBy(() -> new IoTDBConfig("localhost", "root", "secret", "factory;DROP"))
			.isInstanceOf(IllegalArgumentException.class);
		Assertions
			.assertThatThrownBy(
					() -> new IoTDBConfig("localhost", "root", "secret", "root.factory.line1", IoTDBConfig.Model.TABLE))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void shouldBuildTimeseriesStatementsWithoutDatabaseDdlForTreeModel() {
		IoTDBConfig config = new IoTDBConfig("iotdb:6667", "root", "secret", "factory");
		Table.Column temperature = new Table.Column();
		temperature.setName("temperature");
		temperature.setType("float");
		Table.Column online = new Table.Column();
		online.setName("online");
		online.setType("boolean");
		Table table = new Table();
		table.setName("line_1.sensor_2");
		table.setColumns(Set.of(temperature, online));

		Assertions.assertThat(IoTDB.buildCreateStatements(config, table))
			.hasSize(2)
			.noneMatch(sql -> sql.startsWith("CREATE DATABASE") || sql.contains("IF NOT EXISTS"))
			.contains(
					"CREATE TIMESERIES root.factory.line_1.sensor_2.temperature WITH DATATYPE=FLOAT, ENCODING=GORILLA")
			.contains("CREATE TIMESERIES root.factory.line_1.sensor_2.online WITH DATATYPE=BOOLEAN, ENCODING=RLE");
	}

	@Test
	void shouldBuildIdempotentTableSchemaStatementsWithColumnRoles() {
		IoTDBConfig config = new IoTDBConfig("localhost", "root", "secret", "factory", IoTDBConfig.Model.TABLE);
		Table.Column region = new Table.Column();
		region.setName("region");
		region.setRole(Table.Column.Role.TAG);
		Table.Column model = new Table.Column();
		model.setName("model");
		model.setRole(Table.Column.Role.ATTRIBUTE);
		Table.Column temperature = new Table.Column();
		temperature.setName("temperature");
		temperature.setType("float");
		Table.Column online = new Table.Column();
		online.setName("online");
		online.setType("boolean");
		Table.Column description = new Table.Column();
		description.setName("description");
		description.setType("text");
		Table table = new Table();
		table.setName("sensor_reading");
		table.setColumns(Set.of(region, model, temperature, online, description));

		List<String> statements = IoTDB.buildTableModelStatements(config, table);

		Assertions.assertThat(statements)
			.containsExactly("CREATE DATABASE IF NOT EXISTS \"factory\"",
					"CREATE TABLE IF NOT EXISTS \"factory\".\"sensor_reading\" (\"region\" STRING TAG, "
							+ "\"model\" STRING ATTRIBUTE, \"description\" STRING FIELD, \"online\" BOOLEAN FIELD, "
							+ "\"temperature\" FLOAT FIELD)",
					"ALTER TABLE IF EXISTS \"factory\".\"sensor_reading\" ADD COLUMN IF NOT EXISTS \"region\" STRING TAG",
					"ALTER TABLE IF EXISTS \"factory\".\"sensor_reading\" ADD COLUMN IF NOT EXISTS \"model\" STRING ATTRIBUTE",
					"ALTER TABLE IF EXISTS \"factory\".\"sensor_reading\" ADD COLUMN IF NOT EXISTS \"description\" STRING FIELD",
					"ALTER TABLE IF EXISTS \"factory\".\"sensor_reading\" ADD COLUMN IF NOT EXISTS \"online\" BOOLEAN FIELD",
					"ALTER TABLE IF EXISTS \"factory\".\"sensor_reading\" ADD COLUMN IF NOT EXISTS \"temperature\" FLOAT FIELD");
	}

	@Test
	void shouldQuoteReservedTableModelIdentifiers() {
		IoTDBConfig config = new IoTDBConfig("localhost", "root", "secret", "order", IoTDBConfig.Model.TABLE);
		Table.Column column = new Table.Column();
		column.setName("group");
		column.setType("int");
		Table table = new Table();
		table.setName("select");
		table.setColumns(Set.of(column));

		Assertions.assertThat(IoTDB.buildTableModelStatements(config, table))
			.containsExactly("CREATE DATABASE IF NOT EXISTS \"order\"",
					"CREATE TABLE IF NOT EXISTS \"order\".\"select\" (\"group\" INT32 FIELD)",
					"ALTER TABLE IF EXISTS \"order\".\"select\" ADD COLUMN IF NOT EXISTS \"group\" INT32 FIELD");
	}

	@Test
	void shouldRejectInvalidTableModelColumns() {
		IoTDBConfig config = new IoTDBConfig("localhost", "root", "secret", "factory", IoTDBConfig.Model.TABLE);
		Table.Column time = new Table.Column();
		time.setName("time");
		time.setType("timestamp");
		Table tableWithTime = new Table();
		tableWithTime.setName("sensor_reading");
		tableWithTime.setColumns(Set.of(time));

		Assertions.assertThatThrownBy(() -> IoTDB.buildTableModelStatements(config, tableWithTime))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("implicit");

		Table.Column invalidTag = new Table.Column();
		invalidTag.setName("site_id");
		invalidTag.setType("int");
		invalidTag.setRole(Table.Column.Role.TAG);
		Table tableWithInvalidTag = new Table();
		tableWithInvalidTag.setName("sensor_reading");
		tableWithInvalidTag.setColumns(Set.of(invalidTag));

		Assertions.assertThatThrownBy(() -> IoTDB.buildTableModelStatements(config, tableWithInvalidTag))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("STRING");

		Table.Column invalidAttribute = new Table.Column();
		invalidAttribute.setName("site_id");
		invalidAttribute.setType("int");
		invalidAttribute.setRole(Table.Column.Role.ATTRIBUTE);
		Table tableWithInvalidAttribute = new Table();
		tableWithInvalidAttribute.setName("sensor_reading");
		tableWithInvalidAttribute.setColumns(Set.of(invalidAttribute));

		Assertions.assertThatThrownBy(() -> IoTDB.buildTableModelStatements(config, tableWithInvalidAttribute))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("STRING");
	}

	@Test
	void shouldRejectMissingFieldTypesAndDuplicateColumnNames() {
		IoTDBConfig config = new IoTDBConfig("localhost", "root", "secret", "factory", IoTDBConfig.Model.TABLE);
		Table.Column field = new Table.Column();
		field.setName("temperature");
		Table tableWithoutFieldType = new Table();
		tableWithoutFieldType.setName("sensor_reading");
		tableWithoutFieldType.setColumns(Set.of(field));

		Assertions.assertThatThrownBy(() -> IoTDB.buildTableModelStatements(config, tableWithoutFieldType))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("FIELD columns require");

		Table.Column tag = new Table.Column();
		tag.setName("region");
		tag.setRole(Table.Column.Role.TAG);
		Table.Column attribute = new Table.Column();
		attribute.setName("REGION");
		attribute.setRole(Table.Column.Role.ATTRIBUTE);
		Table tableWithDuplicateColumns = new Table();
		tableWithDuplicateColumns.setName("sensor_reading");
		tableWithDuplicateColumns.setColumns(Set.of(tag, attribute));

		Assertions.assertThatThrownBy(() -> IoTDB.buildTableModelStatements(config, tableWithDuplicateColumns))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("unique");
	}

	@Test
	void shouldRejectTableIdentifiersThatCouldAlterTheDdl() {
		IoTDBConfig config = new IoTDBConfig("localhost", "root", "secret", "factory", IoTDBConfig.Model.TABLE);
		Table.Column column = new Table.Column();
		column.setName("temperature;DROP TABLE sensor_reading");
		column.setType("float");
		Table table = new Table();
		table.setName("sensor_reading");
		table.setColumns(Set.of(column));

		Assertions.assertThatThrownBy(() -> IoTDB.buildTableModelStatements(config, table))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("column name");
		table.setName("sensor_reading;DROP");
		column.setName("temperature");

		Assertions.assertThatThrownBy(() -> IoTDB.buildTableModelStatements(config, table))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("table name");
	}

	@Test
	void shouldRejectExistingTableColumnSchemaConflicts() throws SQLException {
		IoTDBConfig config = new IoTDBConfig("localhost", "root", "secret", "factory", IoTDBConfig.Model.TABLE);
		Table.Column temperature = new Table.Column();
		temperature.setName("temperature");
		temperature.setType("float");
		Table table = new Table();
		table.setName("sensor_reading");
		table.setColumns(Set.of(temperature));
		Statement statement = Mockito.mock(Statement.class);
		ResultSet columns = Mockito.mock(ResultSet.class);
		Mockito.when(statement.executeQuery("DESCRIBE \"factory\".\"sensor_reading\"")).thenReturn(columns);
		Mockito.when(columns.next()).thenReturn(true, false);
		Mockito.when(columns.getString("ColumnName")).thenReturn("temperature");
		Mockito.when(columns.getString("DataType")).thenReturn("DOUBLE");
		Mockito.when(columns.getString("Category")).thenReturn("FIELD");

		Assertions
			.assertThatThrownBy(
					() -> IoTDB.validateTableModelSchema(statement, config.getDbName(), table.getName(), table, true))
			.isInstanceOf(SQLException.class)
			.hasMessageContaining("conflicts");
	}

	@Test
	void shouldRejectExistingTableColumnRoleConflicts() throws SQLException {
		IoTDBConfig config = new IoTDBConfig("localhost", "root", "secret", "factory", IoTDBConfig.Model.TABLE);
		Table.Column region = new Table.Column();
		region.setName("region");
		region.setRole(Table.Column.Role.TAG);
		Table table = new Table();
		table.setName("sensor_reading");
		table.setColumns(Set.of(region));
		Statement statement = Mockito.mock(Statement.class);
		ResultSet columns = Mockito.mock(ResultSet.class);
		Mockito.when(statement.executeQuery("DESCRIBE \"factory\".\"sensor_reading\"")).thenReturn(columns);
		Mockito.when(columns.next()).thenReturn(true, false);
		Mockito.when(columns.getString("ColumnName")).thenReturn("region");
		Mockito.when(columns.getString("DataType")).thenReturn("STRING");
		Mockito.when(columns.getString("Category")).thenReturn("ATTRIBUTE");

		Assertions
			.assertThatThrownBy(
					() -> IoTDB.validateTableModelSchema(statement, config.getDbName(), table.getName(), table, true))
			.isInstanceOf(SQLException.class)
			.hasMessageContaining("conflicts");
	}

	@Test
	void shouldAllowMissingColumnsBeforeAddingThemAndRejectThemAfterward() throws SQLException {
		IoTDBConfig config = new IoTDBConfig("localhost", "root", "secret", "factory", IoTDBConfig.Model.TABLE);
		Table.Column temperature = new Table.Column();
		temperature.setName("temperature");
		temperature.setType("float");
		Table table = new Table();
		table.setName("sensor_reading");
		table.setColumns(Set.of(temperature));
		Statement statement = Mockito.mock(Statement.class);
		ResultSet columns = Mockito.mock(ResultSet.class);
		Mockito.when(statement.executeQuery("DESCRIBE \"factory\".\"sensor_reading\"")).thenReturn(columns);
		Mockito.when(columns.next()).thenReturn(false);

		Assertions
			.assertThatCode(
					() -> IoTDB.validateTableModelSchema(statement, config.getDbName(), table.getName(), table, true))
			.doesNotThrowAnyException();
		Assertions
			.assertThatThrownBy(
					() -> IoTDB.validateTableModelSchema(statement, config.getDbName(), table.getName(), table, false))
			.isInstanceOf(SQLException.class)
			.hasMessageContaining("missing requested column");
	}

	@Test
	void shouldRejectTableRolesWhenUsingTheTreeModel() {
		IoTDBConfig config = new IoTDBConfig("localhost", "root", "secret", "factory");
		Table.Column tag = new Table.Column();
		tag.setName("region");
		tag.setType("string");
		tag.setRole(Table.Column.Role.TAG);
		Table table = new Table();
		table.setName("sensor_reading");
		table.setColumns(Set.of(tag));

		Assertions.assertThatThrownBy(() -> IoTDB.buildCreateStatements(config, table))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("FIELD role");
	}

	@Test
	void shouldSkipDatabaseCreationWhenDatabaseAlreadyExists() throws SQLException {
		Statement statement = Mockito.mock(Statement.class);
		ResultSet databases = Mockito.mock(ResultSet.class);
		Mockito.when(statement.executeQuery("SHOW DATABASES")).thenReturn(databases);
		Mockito.when(databases.next()).thenReturn(true, false);
		Mockito.when(databases.getString(1)).thenReturn(" root.factory ");

		IoTDB.ensureDatabase(statement, "root.factory");

		Mockito.verify(statement).executeQuery("SHOW DATABASES");
		Mockito.verify(statement, Mockito.never()).execute("CREATE DATABASE root.factory");
	}

	@Test
	void shouldCreateDatabaseWhenItIsMissing() throws SQLException {
		Statement statement = Mockito.mock(Statement.class);
		ResultSet databases = Mockito.mock(ResultSet.class);
		Mockito.when(statement.executeQuery("SHOW DATABASES")).thenReturn(databases);
		Mockito.when(databases.next()).thenReturn(false);

		IoTDB.ensureDatabase(statement, "root.factory");

		Mockito.verify(statement).execute("CREATE DATABASE root.factory");
	}

	@Test
	void shouldTreatConcurrentDatabaseCreationAsSuccessWhenRecheckFindsIt() throws SQLException {
		Statement statement = Mockito.mock(Statement.class);
		ResultSet beforeCreate = Mockito.mock(ResultSet.class);
		ResultSet afterCreate = Mockito.mock(ResultSet.class);
		SQLException alreadyCreated = new SQLException("database already exists");
		Mockito.when(statement.executeQuery("SHOW DATABASES")).thenReturn(beforeCreate, afterCreate);
		Mockito.when(beforeCreate.next()).thenReturn(false);
		Mockito.when(afterCreate.next()).thenReturn(true, false);
		Mockito.when(afterCreate.getString(1)).thenReturn("root.factory");
		Mockito.when(statement.execute("CREATE DATABASE root.factory")).thenThrow(alreadyCreated);

		IoTDB.ensureDatabase(statement, "root.factory");

		Mockito.verify(statement, Mockito.times(2)).executeQuery("SHOW DATABASES");
	}

	@Test
	void shouldRethrowDatabaseCreationFailureWhenDatabaseRemainsMissing() throws SQLException {
		Statement statement = Mockito.mock(Statement.class);
		ResultSet databases = Mockito.mock(ResultSet.class);
		SQLException createFailure = new SQLException("permission denied");
		Mockito.when(statement.executeQuery("SHOW DATABASES")).thenReturn(databases);
		Mockito.when(databases.next()).thenReturn(false);
		Mockito.when(statement.execute("CREATE DATABASE root.factory")).thenThrow(createFailure);

		Assertions.assertThatThrownBy(() -> IoTDB.ensureDatabase(statement, "root.factory")).isSameAs(createFailure);
	}

	@Test
	void shouldSkipTimeseriesCreationWhenDeviceWildcardShowsItExists() throws SQLException {
		Statement statement = Mockito.mock(Statement.class);
		String devicePath = "root.factory.line_1.sensor_2";
		String timeseriesPath = devicePath + ".temperature";
		Set<String> existingTimeseries = new HashSet<>(Set.of(timeseriesPath));

		IoTDB.ensureTimeseries(statement, devicePath, temperatureSql(timeseriesPath), existingTimeseries);

		Mockito.verify(statement, Mockito.never()).execute(temperatureSql(timeseriesPath));
	}

	@Test
	void shouldCreateMissingTimeseriesAndRememberIt() throws SQLException {
		Statement statement = Mockito.mock(Statement.class);
		String devicePath = "root.factory.line_1.sensor_2";
		String timeseriesPath = devicePath + ".temperature";
		Set<String> existingTimeseries = new HashSet<>();

		IoTDB.ensureTimeseries(statement, devicePath, temperatureSql(timeseriesPath), existingTimeseries);

		Mockito.verify(statement).execute(temperatureSql(timeseriesPath));
		Assertions.assertThat(existingTimeseries).contains(timeseriesPath);
	}

	@Test
	void shouldTreatConcurrentTimeseriesCreationAsSuccessWhenWildcardRecheckFindsIt() throws SQLException {
		Statement statement = Mockito.mock(Statement.class);
		ResultSet afterCreate = Mockito.mock(ResultSet.class);
		String devicePath = "root.factory.line_1.sensor_2";
		String timeseriesPath = devicePath + ".temperature";
		String showSql = "SHOW TIMESERIES " + devicePath + ".*";
		String createSql = temperatureSql(timeseriesPath);
		SQLException alreadyCreated = new SQLException("timeseries already exists");
		Mockito.when(statement.executeQuery(showSql)).thenReturn(afterCreate);
		Mockito.when(afterCreate.next()).thenReturn(true, false);
		Mockito.when(afterCreate.getString(1)).thenReturn(timeseriesPath);
		Mockito.when(statement.execute(createSql)).thenThrow(alreadyCreated);
		Set<String> existingTimeseries = new HashSet<>();

		IoTDB.ensureTimeseries(statement, devicePath, createSql, existingTimeseries);

		Mockito.verify(statement).executeQuery(showSql);
		Assertions.assertThat(existingTimeseries).contains(timeseriesPath);
	}

	@Test
	void shouldRethrowTimeseriesCreationFailureWhenWildcardRecheckDoesNotFindIt() throws SQLException {
		Statement statement = Mockito.mock(Statement.class);
		ResultSet afterCreate = Mockito.mock(ResultSet.class);
		String devicePath = "root.factory.line_1.sensor_2";
		String timeseriesPath = devicePath + ".temperature";
		String showSql = "SHOW TIMESERIES " + devicePath + ".*";
		String createSql = temperatureSql(timeseriesPath);
		SQLException createFailure = new SQLException("permission denied");
		Mockito.when(statement.executeQuery(showSql)).thenReturn(afterCreate);
		Mockito.when(afterCreate.next()).thenReturn(false);
		Mockito.when(statement.execute(createSql)).thenThrow(createFailure);

		Assertions.assertThatThrownBy(() -> IoTDB.ensureTimeseries(statement, devicePath, createSql, new HashSet<>()))
			.isSameAs(createFailure);
	}

	@Test
	void shouldRejectDevicePathOutsideConfiguredDatabase() {
		IoTDBConfig config = new IoTDBConfig("localhost", "root", "secret", "factory");

		Assertions.assertThatThrownBy(() -> IoTDB.resolveDevicePath(config.getDatabasePath(), "root.other.sensor"))
			.isInstanceOf(IllegalArgumentException.class);
		Assertions.assertThatThrownBy(() -> IoTDB.resolveDevicePath(config.getDatabasePath(), "sensor;DROP"))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void shouldMapPlatformTypesToIoTDBTypes() {
		Assertions.assertThat(IoTDBColumnType.fromCode("int")).isEqualTo(IoTDBColumnType.INT32);
		Assertions.assertThat(IoTDBColumnType.fromCode("long")).isEqualTo(IoTDBColumnType.INT64);
		Assertions.assertThat(IoTDBColumnType.fromCode("enum")).isEqualTo(IoTDBColumnType.STRING);
		Assertions.assertThatThrownBy(() -> IoTDBColumnType.fromCode("decimal"))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void shouldResolveTheIotdbStoragePolicy() {
		SourceV source = new SourceV("localhost", "factory", "root", "secret");

		Assertions.assertThat(StoragePolicy.getByCode("iotdb").toDataSource(source)).isInstanceOf(IoTDB.class);
		IoTDB tableModelDataSource = (IoTDB) StoragePolicy.getByCode("table_model").toDataSource(source);
		IoTDBConfig tableModelConfig = (IoTDBConfig) ReflectionTestUtils.getField(tableModelDataSource, "config");
		Assertions.assertThat(tableModelConfig.getModel()).isEqualTo(IoTDBConfig.Model.TABLE);
	}

	private static String temperatureSql(String path) {
		return "CREATE TIMESERIES " + path + " WITH DATATYPE=FLOAT, ENCODING=GORILLA";
	}

}
