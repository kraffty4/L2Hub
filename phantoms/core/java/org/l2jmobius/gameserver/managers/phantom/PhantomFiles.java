// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Properties;

/**
 * L2Hub: замена файла, который у мира в одном экземпляре (летопись, рынок, доброе имя, хозяева напарников). Подмена имени может лечь на диск раньше содержимого: выключат
 * свет между ними — и под именем файла окажутся нули. Поэтому новое содержимое сперва сбрасывается на диск и только потом получает своё имя.
 */
public final class PhantomFiles
{
	private PhantomFiles()
	{
	}

	public static void replace(Path file, CharSequence text) throws IOException
	{
		Files.createDirectories(file.toAbsolutePath().getParent());
		final Path next = file.resolveSibling(file.getFileName() + ".tmp");
		try (FileChannel out = FileChannel.open(next, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE))
		{
			final ByteBuffer data = StandardCharsets.UTF_8.encode(text.toString());
			while (data.hasRemaining())
			{
				out.write(data);
			}
			out.force(true);
		}
		try
		{
			Files.move(next, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		}
		catch (AtomicMoveNotSupportedException e)
		{
			Files.move(next, file, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	static void replace(Path file, Iterable<String> lines) throws IOException
	{
		final StringBuilder text = new StringBuilder();
		for (String line : lines)
		{
			text.append(line).append(System.lineSeparator());
		}
		replace(file, text);
	}

	static void replace(Path file, Properties values, String comment) throws IOException
	{
		final StringWriter text = new StringWriter();
		values.store(text, comment);
		replace(file, text.toString());
	}
}
