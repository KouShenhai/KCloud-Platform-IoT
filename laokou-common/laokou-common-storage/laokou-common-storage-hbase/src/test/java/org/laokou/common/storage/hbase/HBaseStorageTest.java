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

package org.laokou.common.storage.hbase;

import org.apache.hadoop.conf.Configuration;
import org.apache.hadoop.hbase.Cell;
import org.apache.hadoop.hbase.CellUtil;
import org.apache.hadoop.hbase.ClusterMetrics;
import org.apache.hadoop.hbase.HConstants;
import org.apache.hadoop.hbase.NamespaceDescriptor;
import org.apache.hadoop.hbase.NamespaceNotFoundException;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.Admin;
import org.apache.hadoop.hbase.client.BufferedMutator;
import org.apache.hadoop.hbase.client.BufferedMutatorParams;
import org.apache.hadoop.hbase.client.ColumnFamilyDescriptor;
import org.apache.hadoop.hbase.client.Connection;
import org.apache.hadoop.hbase.client.Durability;
import org.apache.hadoop.hbase.client.Put;
import org.apache.hadoop.hbase.client.TableDescriptor;
import org.apache.hadoop.hbase.io.compress.Compression;
import org.apache.hadoop.hbase.util.Bytes;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.laokou.common.i18n.common.exception.BizException;
import org.laokou.common.storage.StorageManager;
import org.laokou.common.storage.config.StorageCoreAutoConfiguration;
import org.laokou.common.storage.hbase.config.HBaseStorageAutoConfiguration;
import org.laokou.common.storage.model.AddColumnRequest;
import org.laokou.common.storage.model.BatchInsertRequest;
import org.laokou.common.storage.model.ColumnDefinition;
import org.laokou.common.storage.model.ColumnRole;
import org.laokou.common.storage.model.ColumnType;
import org.laokou.common.storage.model.StorageConfig;
import org.laokou.common.storage.model.StorageType;
import org.laokou.common.storage.model.TableDefinition;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.io.IOException;
import java.time.Instant;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * HBase 存储模块单元测试：覆盖 ZK/MasterRegistry 配置解析、防热点加盐 RowKey、预分区建表、动态列族扩展、BufferedMutator
 * 写入及自动装配.
 *
 * @author laokou
 */
class HBaseStorageTest {

	@Test
	void testConfigResolverAndConfigurationBuilding() {
		StorageConfig zkCfg = StorageConfig.builder()
			.id("hbase-1")
			.type(StorageType.HBASE)
			.endpoint("zk1:2181,zk2:2181,zk3:2181/hbase-iot?columnFamily=m&saltBuckets=16&compression=SNAPPY&ttl=86400")
			.dbName("iot_ns")
			.properties(Map.of("hbase.client.scanner.caching", 500))
			.build();

		HBaseConfigResolver.ZooKeeperEndpoint zk = HBaseConfigResolver.resolveZooKeeperEndpoint(zkCfg);
		Assertions.assertEquals("zk1,zk2,zk3", zk.quorum());
		Assertions.assertEquals(2181, zk.clientPort());
		Assertions.assertEquals("/hbase-iot", zk.znodeParent());
		Assertions.assertEquals(TableName.valueOf("iot_ns", "p_1001"),
				HBaseConfigResolver.resolveTableName(zkCfg, "p_1001"));
		Assertions.assertEquals(TableName.valueOf("custom_ns", "p_2"),
				HBaseConfigResolver.resolveTableName(zkCfg, "custom_ns:p_2"));
		Assertions.assertEquals("m", HBaseConfigResolver.resolveDefaultColumnFamily(zkCfg, Map.of()));
		Assertions.assertEquals(16, HBaseConfigResolver.resolveSaltBuckets(zkCfg, Map.of()));
		Assertions.assertEquals(Compression.Algorithm.SNAPPY, HBaseConfigResolver.resolveCompression(zkCfg, Map.of()));
		Assertions.assertEquals(86400, HBaseConfigResolver.resolveTtlSeconds(zkCfg, Map.of()));

		byte[][] splits = HBaseConfigResolver.buildSaltSplitKeys(16);
		Assertions.assertEquals(15, splits.length);
		Assertions.assertEquals("01_", Bytes.toString(splits[0]));
		Assertions.assertEquals("0f_", Bytes.toString(splits[14]));

		HBaseConnectionFactory factory = new HBaseConnectionFactory();
		Configuration conf = factory.buildConfiguration(zkCfg, false);
		Assertions.assertEquals("zk1,zk2,zk3", conf.get(HConstants.ZOOKEEPER_QUORUM));
		Assertions.assertEquals(2181, conf.getInt(HConstants.ZOOKEEPER_CLIENT_PORT, 0));
		Assertions.assertEquals("/hbase-iot", conf.get(HConstants.ZOOKEEPER_ZNODE_PARENT));
		Assertions.assertEquals(500, conf.getInt("hbase.client.scanner.caching", 0));

		// MasterRegistry mode
		StorageConfig masterCfg = StorageConfig.builder()
			.id("hbase-master")
			.type(StorageType.HBASE)
			.endpoint("master1:16000,master2")
			.properties(Map.of("registry", "master"))
			.build();
		Configuration masterConf = factory.buildConfiguration(masterCfg, true);
		Assertions.assertEquals("org.apache.hadoop.hbase.client.MasterRegistry",
				masterConf.get("hbase.client.registry.impl"));
		Assertions.assertEquals("master1:16000,master2:16000", masterConf.get("hbase.masters"));
		Assertions.assertEquals(1, masterConf.getInt(HConstants.HBASE_CLIENT_RETRIES_NUMBER, 0));
	}

	@Test
	void testPutConverterSaltedRowKeyColumnFamiliesAndBinaryEncoding() {
		StorageConfig cfg = StorageConfig.builder()
			.id("hbase-1")
			.type(StorageType.HBASE)
			.endpoint("127.0.0.1:2181")
			.dbName("iot")
			.properties(Map.of("saltBuckets", 16, "separateTagFamily", true, "skipWal", true))
			.build();

		List<ColumnDefinition> defs = List.of(
				ColumnDefinition.builder().name("ts").type(ColumnType.TIMESTAMP).role(ColumnRole.TIME).build(),
				ColumnDefinition.builder().name("device_sn").type(ColumnType.VARCHAR).role(ColumnRole.TAG).build(),
				ColumnDefinition.builder().name("temperature").type(ColumnType.FLOAT).build());

		Map<String, Object> row = new LinkedHashMap<>();
		row.put("ts", Instant.ofEpochMilli(1700000000000L));
		row.put("device_sn", "CNC-001");
		row.put("temperature", 25.5F);
		row.put("meta:firmware", "v2.1");

		BatchInsertRequest req = BatchInsertRequest.builder()
			.tableName("p_1")
			.timeColumn("ts")
			.columnDefinitions(defs)
			.rows(List.of(row))
			.build();

		List<Put> puts = HBasePutConverter.toPuts(req, cfg, Map.of());
		Assertions.assertEquals(1, puts.size());
		Put put = puts.get(0);
		String rowKey = Bytes.toString(put.getRow());
		// Format: <2-hex-salt>_CNC-001_<19-digit-reverse-ts>
		Assertions.assertTrue(rowKey.matches("^[0-9a-f]{2}_CNC-001_\\d{19}$"));
		Assertions.assertEquals(Durability.SKIP_WAL, put.getDurability());

		// TAG -> family "t", FIELD -> family "d", explicit "meta:firmware" -> family
		// "meta"
		List<Cell> tagCells = put.get(Bytes.toBytes("t"), Bytes.toBytes("device_sn"));
		Assertions.assertEquals(1, tagCells.size());
		Assertions.assertEquals("CNC-001", Bytes.toString(CellUtil.cloneValue(tagCells.get(0))));

		List<Cell> tempCells = put.get(Bytes.toBytes("d"), Bytes.toBytes("temperature"));
		Assertions.assertEquals(1, tempCells.size());
		Assertions.assertEquals("25.5", Bytes.toString(CellUtil.cloneValue(tempCells.get(0))));

		List<Cell> metaCells = put.get(Bytes.toBytes("meta"), Bytes.toBytes("firmware"));
		Assertions.assertEquals(1, metaCells.size());
		Assertions.assertEquals("v2.1", Bytes.toString(CellUtil.cloneValue(metaCells.get(0))));

		// Binary value encoding check
		Assertions.assertArrayEquals(Bytes.toBytes(42L), HBasePutConverter.encodeValue(42L, true));
		Assertions.assertArrayEquals(Bytes.toBytes(25.5F), HBasePutConverter.encodeValue(25.5F, true));
	}

	@Test
	@SuppressWarnings("unchecked")
	void testStorageClientLifecycleNamespacePreSplitDynamicCfAndBufferedMutator() throws IOException {
		Connection mockConn = Mockito.mock(Connection.class);
		Admin mockAdmin = Mockito.mock(Admin.class);
		BufferedMutator mockMutator = Mockito.mock(BufferedMutator.class);
		ClusterMetrics mockMetrics = Mockito.mock(ClusterMetrics.class);

		Mockito.when(mockConn.isClosed()).thenReturn(false);
		Mockito.when(mockConn.getAdmin()).thenReturn(mockAdmin);
		Mockito.when(mockConn.getBufferedMutator(Mockito.any(BufferedMutatorParams.class))).thenReturn(mockMutator);
		Mockito.when(mockMetrics.getHBaseVersion()).thenReturn("2.5.3");
		Mockito.when(mockAdmin.getClusterMetrics(EnumSet.of(ClusterMetrics.Option.HBASE_VERSION)))
			.thenReturn(mockMetrics);

		HBaseConnectionFactory mockFactory = Mockito.mock(HBaseConnectionFactory.class);
		Mockito.when(mockFactory.createConnection(Mockito.any(StorageConfig.class))).thenReturn(mockConn);
		Mockito.when(mockFactory.createConnection(Mockito.any(StorageConfig.class), Mockito.eq(true), Mockito.isNull()))
			.thenReturn(mockConn);

		StorageConfig cfg = StorageConfig.builder()
			.id("hbase-iot")
			.type(StorageType.HBASE)
			.endpoint("127.0.0.1:2181")
			.dbName("iot_ns")
			.properties(Map.of("saltBuckets", 8, "compression", "LZ4", "ttl", 3600))
			.build();

		HBaseStorageProvider provider = new HBaseStorageProvider(mockFactory);
		Assertions.assertTrue(provider.supports("HBase"));
		HBaseStorageClient client = (HBaseStorageClient) provider.createClient(cfg);

		// 1. testConnection
		Assertions.assertDoesNotThrow(client::testConnection);

		// 2. open
		client.open();
		Assertions.assertTrue(client.isOpen());
		Assertions.assertSame(mockConn, client.getConnection());

		// 3. createTable auto-creates missing namespace & pre-splits into 8 regions
		TableName expectedTable = TableName.valueOf("iot_ns", "p_1");
		Mockito.when(mockAdmin.getNamespaceDescriptor("iot_ns")).thenThrow(new NamespaceNotFoundException("iot_ns"));
		Mockito.when(mockAdmin.tableExists(expectedTable)).thenReturn(false);

		TableDefinition tableDef = TableDefinition.builder()
			.name("p_1")
			.timeColumn("ts")
			.tags(List
				.of(ColumnDefinition.builder().name("device_sn").type(ColumnType.VARCHAR).role(ColumnRole.TAG).build()))
			.columns(List.of(
					ColumnDefinition.builder().name("ts").type(ColumnType.TIMESTAMP).role(ColumnRole.TIME).build(),
					ColumnDefinition.builder().name("temp").type(ColumnType.FLOAT).build()))
			.build();
		client.createTable(tableDef);

		Mockito.verify(mockAdmin, Mockito.times(1)).createNamespace(Mockito.any(NamespaceDescriptor.class));
		ArgumentCaptor<TableDescriptor> tdCaptor = ArgumentCaptor.forClass(TableDescriptor.class);
		ArgumentCaptor<byte[][]> splitCaptor = ArgumentCaptor.forClass(byte[][].class);
		Mockito.verify(mockAdmin, Mockito.times(1)).createTable(tdCaptor.capture(), splitCaptor.capture());
		Assertions.assertEquals(expectedTable, tdCaptor.getValue().getTableName());
		Assertions.assertEquals(Compression.Algorithm.LZ4,
				tdCaptor.getValue().getColumnFamily(Bytes.toBytes("d")).getCompressionType());
		Assertions.assertEquals(3600, tdCaptor.getValue().getColumnFamily(Bytes.toBytes("d")).getTimeToLive());
		Assertions.assertEquals(7, splitCaptor.getValue().length);

		// 4. addColumns adds new column family if missing, ignores existing family
		TableDescriptor existingTd = tdCaptor.getValue();
		Mockito.when(mockAdmin.getDescriptor(expectedTable)).thenReturn(existingTd);
		client.addColumns(AddColumnRequest.builder()
			.tableName("p_1")
			.columns(List.of(ColumnDefinition.builder().name("humidity").type(ColumnType.DOUBLE).build(),
					ColumnDefinition.builder().name("ext:firmware").type(ColumnType.VARCHAR).build()))
			.build());
		ArgumentCaptor<ColumnFamilyDescriptor> cfCaptor = ArgumentCaptor.forClass(ColumnFamilyDescriptor.class);
		Mockito.verify(mockAdmin, Mockito.times(1)).addColumnFamily(Mockito.eq(expectedTable), cfCaptor.capture());
		Assertions.assertEquals("ext", cfCaptor.getValue().getNameAsString());

		// 5. batchInsert chunks via BufferedMutator
		Map<String, Object> r1 = Map.of("ts", Instant.ofEpochMilli(1700000000000L), "device_sn", "D-1", "temp", 22.0F);
		Map<String, Object> r2 = Map.of("ts", Instant.ofEpochMilli(1700000001000L), "device_sn", "D-2", "temp", 23.0F);
		Map<String, Object> r3 = Map.of("ts", Instant.ofEpochMilli(1700000002000L), "device_sn", "D-3", "temp", 24.0F);
		int inserted = client
			.batchInsert(BatchInsertRequest.builder().tableName("p_1").batchSize(2).rows(List.of(r1, r2, r3)).build());
		Assertions.assertEquals(3, inserted);
		Mockito.verify(mockMutator, Mockito.times(2)).mutate(Mockito.anyList());
		Mockito.verify(mockMutator, Mockito.times(2)).flush();

		// 6. IO error wrapped in BizException
		Mockito.doThrow(new IOException("region server unavailable")).when(mockMutator).flush();
		Assertions.assertThrows(BizException.class,
				() -> client.batchInsert(BatchInsertRequest.builder().tableName("p_1").rows(List.of(r1)).build()));

		client.close();
		Assertions.assertFalse(client.isOpen());
	}

	@Test
	void testAutoConfigurationRegistersHBaseProvider() {
		try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
			context.register(StorageCoreAutoConfiguration.class, HBaseStorageAutoConfiguration.class);
			context.refresh();
			StorageManager manager = context.getBean(StorageManager.class);
			Assertions.assertTrue(manager.supportsType(StorageType.HBASE));
		}
	}

}
