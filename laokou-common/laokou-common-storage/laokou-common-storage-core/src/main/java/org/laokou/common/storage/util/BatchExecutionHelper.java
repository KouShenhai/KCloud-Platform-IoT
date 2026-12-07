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

package org.laokou.common.storage.util;

import org.laokou.common.i18n.common.exception.BizException;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.function.ToIntFunction;

/**
 * 高并发分片批处理执行辅助器：单分片或 parallelism=1 时零开销顺序执行；多分片并发时基于 Java 25 虚拟线程 + 信号量有界并发执行.
 *
 * @author laokou
 */
public final class BatchExecutionHelper {

	private BatchExecutionHelper() {
	}

	public static <T> List<List<T>> partition(List<T> items, int batchSize) {
		if (items == null || items.isEmpty()) {
			return List.of();
		}
		int effectiveSize = Math.max(1, batchSize);
		int count = (items.size() + effectiveSize - 1) / effectiveSize;
		List<List<T>> chunks = new ArrayList<>(count);
		for (int start = 0; start < items.size(); start += effectiveSize) {
			chunks.add(items.subList(start, Math.min(start + effectiveSize, items.size())));
		}
		return chunks;
	}

	public static <T> int executeChunks(List<T> chunks, int parallelism, ToIntFunction<T> executor) {
		if (chunks == null || chunks.isEmpty()) {
			return 0;
		}
		if (chunks.size() == 1 || parallelism <= 1) {
			int total = 0;
			for (T chunk : chunks) {
				total += executor.applyAsInt(chunk);
			}
			return total;
		}
		int permits = Math.min(parallelism, chunks.size());
		Semaphore semaphore = new Semaphore(permits);
		List<Future<Integer>> futures = new ArrayList<>(chunks.size());
		try (ExecutorService vte = Executors.newVirtualThreadPerTaskExecutor()) {
			for (T chunk : chunks) {
				futures.add(vte.submit(() -> {
					semaphore.acquire();
					try {
						return executor.applyAsInt(chunk);
					}
					finally {
						semaphore.release();
					}
				}));
			}
			int total = 0;
			for (Future<Integer> future : futures) {
				total += future.get();
			}
			return total;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new BizException("B_Storage_BatchInterrupted", "并发批量写入被中断：" + ex.getMessage(), ex);
		}
		catch (ExecutionException ex) {
			Throwable cause = ex.getCause();
			if (cause instanceof BizException bizEx) {
				throw bizEx;
			}
			if (cause instanceof RuntimeException runtimeEx) {
				throw runtimeEx;
			}
			throw new BizException("B_Storage_BatchInsertFailed",
					"并发批量写入失败：" + (cause != null ? cause.getMessage() : ex.getMessage()), cause);
		}
	}

}
