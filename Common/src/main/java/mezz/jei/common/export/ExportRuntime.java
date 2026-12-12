/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package mezz.jei.common.export;

import mezz.jei.api.runtime.IJeiRuntime;
import org.jetbrains.annotations.Nullable;

/**
 * 导出用的 JEI runtime 句柄。
 *
 * <p>这个分支没有全局的 runtime 访问器，因此由 {@code JeiStarter} 在 runtime 建好后填入。
 * 只有导出器会读它，非导出时不做任何事。
 */
public final class ExportRuntime {

	@Nullable
	private static volatile IJeiRuntime runtime;

	private ExportRuntime() {
	}

	public static void set(IJeiRuntime jeiRuntime) {
		runtime = jeiRuntime;
	}

	public static IJeiRuntime get() {
		IJeiRuntime value = runtime;
		if (value == null) {
			throw new IllegalStateException("JEI runtime is not available yet.");
		}
		return value;
	}
}
