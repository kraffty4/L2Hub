# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Код сделок High Five для проверок гонок: куски Mobius как есть, поверх них — врезки из glue.patch, вокруг — заглушки.

Сами проверки — test_sell_race.py и test_deal_race.py. Тексты взяты из базы врезок (архив Mobius и моды хроники). Описания
методов и запись в журналы сокращены там, где врезки их не задевают."""
from pathlib import Path
import re


GLUE = Path(__file__).resolve().parents[2] / "phantoms/ct26_highfive/glue.patch"


def patched(text, name, hunks):
    """Текст Mobius с врезками файла name. Врезки не из этого куска пропускаем, подошедших должно быть ровно hunks."""
    glue = GLUE.read_bytes().decode("utf-8").replace("\r\n", "\n")
    diff, = (x for x in glue.split("diff --git ")[1:] if x.splitlines()[0].endswith("/" + name))
    text, place, applied = "\n" + text, 0, 0
    for hunk in diff.split("\n@@ ")[1:]:
        lines = [line for line in hunk.split("\n")[1:] if line[:1] in ("+", "-", " ")]
        old, new = ("\n" + "".join(line[1:].rstrip() + "\n" for line in lines if line[0] != skip) for skip in "+-")
        at = text.find(old, place)     # врезки идут по порядку файла, одинаковые места различает только он
        if at >= 0:
            text, place, applied = text[:at] + new + text[at + len(old):], at + len(new) - 1, applied + 1
    assert applied == hunks, f"{name}: подошло врезок {applied}, ожидалось {hunks}"
    return text[1:].replace("org.l2jmobius.gameserver.managers.phantom.", "")


def body(text, signature):
    """Метод целиком: от сигнатуры до закрывающей скобки."""
    start = text.index("\t" + signature)
    return text[start:text.index("\n\t}\n", start) + 4]


def quiet(text):
    """Без обрывка описания в конце и без оповещения скриптов."""
    if "*/" not in text[text.rindex("\t/**\n"):]:
        text = text[:text.rindex("\t/**\n")]
    return re.sub(r"\t\t// Notify to scripts\n\t\tif .*?\n\t\t}\n", "", text, flags=re.S)


def model(now):
    """Заглушки со счётом стопок, сумкой и кошельком: now — с врезками, иначе чистый Mobius. Поля on… — точки для чужого потока."""
    fix = patched if now else lambda text, name, hunks: text
    fields = fix(ITEM_FIELDS, "Item.java", 1)
    count = fix(ITEM_COUNT, "Item.java", 4)
    count = count[:count.rindex("\t/**\n")]
    # Запись в журналы к счёту не относится.
    log, audit = count.index("\t\t\tif ((GeneralConfig.LOG_ITEMS"), count.index("GMAudit.logAction(")
    count = count[:log] + "\t\t\t{\n" + count[count.index("\n", audit) + 1:]
    # Списание без монитора вещи недопустимо: на нём держатся проверки остатка.
    for sign in ("void", "boolean"):
        count = count.replace(sign + " changeCount(ItemProcessType process, long count, Player creator, Object reference)\n\t{\n",
                              sign + " changeCount(ItemProcessType process, long count, Player creator, Object reference)\n\t{\n"
                              "assert (count >= 0) || Thread.holdsLock(this);\n")
    count = count.replace("public void setCount(long count)\n\t{\n", "public void setCount(long count)\n\t{\nonce(onSet, () -> onSet = null);\n")
    count = count.replace("public boolean spendAll(long count)\n\t{\n", "public boolean spendAll(long count)\n\t{\nonce(onSpend, () -> onSpend = null);\n")
    count = count.replace("\t\treturn _count;\n", "final long value = _count;\ncounted();\nreturn value;\n")
    remove = fix(BAG_REMOVE, "PlayerInventory.java", 1)
    purse = quiet(fix(BAG_PURSE, "PlayerInventory.java", 1))
    late = "Item.once(onAdena, () -> onAdena = null);\n"
    purse = purse.replace("\t\treturn _adena;\n", "final Item value = _adena;\n" + late + "return value;\n")
    purse = purse.replace("\t\t_adena = adena;\n", "\t\t_adena = adena;\n" + late)
    head = "public Item getAncientAdenaInstance()\n\t{\n"
    purse = purse.replace(head, head + "Item.once(onAncient, () -> onAncient = null);\n")
    moves = quiet(fix(BAG_MOVES, "PlayerInventory.java", 4))
    head = "transferItem(ItemProcessType process, int objectId, long count, ItemContainer target, Player actor, Object reference)\n\t{\n"
    moves = moves.replace(head, head + "Item.once(onTransfer, () -> onTransfer = null);\n")
    at = moves.index("\t\treturn item;\n")
    moves = moves[:at] + "Item.once(onMoved, () -> onMoved = null);\n" + moves[at:]
    wallet = quiet(fix(WALLET, "Player.java", 3))
    remove = remove.replace("super.removeItem(item)", "removed(item)")
    # Выдача вещи: добавление в сумку и всё, что обращается к результату.
    give = "void give(ItemProcessType process, Item item, Object reference)\n{\n" + fix(GIVE, "Player.java", 1) + "}\n"
    give += "Item give(ItemProcessType process, int itemId, long count, int enchantLevel, Object reference)\n{\n"
    give += "final ItemTemplate item = ItemData.getInstance().getTemplate(itemId);\n" + fix(CREATE, "Player.java", 1) + "return createdItem;\n}\n}\n"
    give += fix(ARROWS, "Player.java", 1)
    code = STUBS.replace("/*fields*/", fields).replace("/*count*/", count).replace("/*container*/", fix(CONTAINER, "ItemContainer.java", 7))
    for mark, part in (("remove", remove), ("purse", purse), ("moves", moves), ("wallet", wallet + give.replace("org.l2jmobius.gameserver.managers.phantom.", "")), ("drop", DROP)):
        code = code.replace(f"/*{mark}*/", part.replace("\t@Override\n", ""))
    return code



ITEM_FIELDS = """\
	private int _dropperObjectId = 0;

	/** Quantity of the item */
	private long _count;
	/** Initial Quantity of the item */
	private long _initCount;
	/** Remaining time (in miliseconds) */
"""

ITEM_COUNT = """\
	/**
	 * Sets the quantity of the item.
	 * @param count the new count to set
	 */
	public void setCount(long count)
	{
		if (_count == count)
		{
			return;
		}

		_count = count >= -1 ? count : 0;
		_storedInDb = false;
	}

	/**
	 * @return Returns the count.
	 */
	public long getCount()
	{
		return _count;
	}

	/**
	 * Sets the quantity of the item.<br>
	 * <u><i>Remark :</i></u> If loc and loc_data different from database, say datas not up-to-date
	 * @param process : ItemProcessType identifier of process triggering this action
	 * @param count : int
	 * @param creator : Player Player requesting the item creation
	 * @param reference : Object Object referencing current action like NPC selling item or previous item in transformation
	 */
	public void changeCount(ItemProcessType process, long count, Player creator, Object reference)
	{
		if (count == 0)
		{
			return;
		}

		final long old = _count;
		final long max = _itemId == ADENA_ID ? MAX_ADENA : Long.MAX_VALUE;
		if ((count > 0) && (_count > (max - count)))
		{
			setCount(max);
		}
		else
		{
			setCount(_count + count);
		}

		if (_count < 0)
		{
			setCount(0);
		}

		_storedInDb = false;

		if ((process != null) && (process != ItemProcessType.NONE))
		{
			if ((GeneralConfig.LOG_ITEMS && ((!GeneralConfig.LOG_ITEMS_SMALL_LOG) && (!GeneralConfig.LOG_ITEMS_IDS_ONLY))) || (GeneralConfig.LOG_ITEMS_SMALL_LOG && (_itemTemplate.isEquipable() || (_itemTemplate.getId() == ADENA_ID))) || (GeneralConfig.LOG_ITEMS_IDS_ONLY && GeneralConfig.LOG_ITEMS_IDS_LIST.contains(_itemTemplate.getId())))
				GMAudit.logAction(creator.toString(), StringUtil.concat(String.valueOf(process), "(id: ", String.valueOf(_itemId), " objId: ", String.valueOf(getObjectId()), " name: ", getName(), " count: ", String.valueOf(count), ")"), targetName, StringUtil.concat("Object referencing this action is: ", referenceName));
			}
		}
	}

	/**
	 * Return true if item can be enchanted
"""

CONTAINER = """\
	public Item addItem(ItemProcessType process, Item item, Player actor, Object reference)
	{
		Item newItem = item;
		final Item olditem = getItemByItemId(newItem.getId());

		// If stackable item is found in inventory just add to current quantity.
		if ((olditem != null) && olditem.isStackable())
		{
			final long count = newItem.getCount();
			olditem.changeCount(process, count, actor, reference);
			olditem.setLastChange(Item.MODIFIED);

			// And destroys the item
			ItemManager.destroyItem(process, newItem, actor, reference);
			newItem.updateDatabase();
			newItem = olditem;
		}
		else // If item hasn't be found in inventory, create new one.
		{
			newItem.setOwnerId(process, getOwnerId(), actor, reference);
			newItem.setItemLocation(getBaseLocation());
			newItem.setLastChange((Item.ADDED));

			// Add item in inventory.
			addItem(newItem);
		}

		refreshWeight();
		return newItem;
	}

	/**
	 * @param reference : Object Object referencing current action like NPC selling item or previous item in transformation
	 * @return Item corresponding to the new item or the updated item in inventory
	 */
	public Item addItem(ItemProcessType process, int itemId, long count, Player actor, Object reference)
	{
		Item item = getItemByItemId(itemId);

		// If stackable item is found in inventory just add to current quantity.
		if ((item != null) && item.isStackable())
		{
			item.changeCount(process, count, actor, reference);
			item.setLastChange(Item.MODIFIED);
		}
		else // If item hasn't be found in inventory, create new one.
		{
			final InventoryUpdate iu = new InventoryUpdate();
			for (int i = 0; i < count; i++)
			{
				final ItemTemplate template = ItemData.getInstance().getTemplate(itemId);
				if (template == null)
				{
					LOGGER.warning("Invalid ItemId (" + itemId + ") requested by " + (actor != null ? actor : process));
					return null;
				}

				item = ItemManager.createItem(process, itemId, template.isStackable() ? count : 1, actor, reference);
				item.setOwnerId(getOwnerId());
				item.setItemLocation(getBaseLocation());
				item.setLastChange(Item.ADDED);
				item.setEnchantLevel(template.getDefaultEnchantLevel());

				// Add item in inventory.
				addItem(item);

				// Add additional items to InventoryUpdate.
				if ((count > 1) && (i < (count - 1)))
				{
					iu.addNewItem(item);
				}

				// If stackable, end loop as entire count is included in 1 instance of item.
				if (template.isStackable() || !GeneralConfig.MULTIPLE_ITEM_DROP)
				{
					break;
				}
			}

			// If additional items where created send InventoryUpdate.
			if ((count > 1) && (item != null) && !item.isStackable() && (item.getItemLocation() == ItemLocation.INVENTORY))
			{
				actor.sendInventoryUpdate(iu);
			}
		}

		refreshWeight();
		return item;
	}

	/**
	 * @param reference Object Object referencing current action like NPC selling item or previous item in transformation
	 * @return Item corresponding to the new item or the updated item in inventory
	 */
	public Item transferItem(ItemProcessType process, int objectId, long countValue, ItemContainer target, Player actor, Object reference)
	{
		if (target == null)
		{
			return null;
		}

		final Item sourceitem = getItemByObjectId(objectId);
		if (sourceitem == null)
		{
			return null;
		}

		Item targetitem = sourceitem.isStackable() ? target.getItemByItemId(sourceitem.getId()) : null;
		synchronized (sourceitem)
		{
			// Check if this item still present in this container.
			if (getItemByObjectId(objectId) != sourceitem)
			{
				return null;
			}

			// Check if requested quantity is available.
			long count = countValue;
			if (count > sourceitem.getCount())
			{
				count = sourceitem.getCount();
			}

			// If possible, move entire item object.
			if ((sourceitem.getCount() == count) && (targetitem == null) && !sourceitem.isStackable())
			{
				removeItem(sourceitem);
				target.addItem(process, sourceitem, actor, reference);
				targetitem = sourceitem;
			}
			else
			{
				if (sourceitem.getCount() > count) // If possible, only update counts.
				{
					sourceitem.changeCount(process, -count, actor, reference);
				}
				else // Otherwise destroy old item.
				{
					removeItem(sourceitem);
					ItemManager.destroyItem(process, sourceitem, actor, reference);
				}

				if (targetitem != null) // If possible, only update counts.
				{
					targetitem.changeCount(process, count, actor, reference);
				}
				else // Otherwise add new item.
				{
					targetitem = target.addItem(process, sourceitem.getId(), count, actor, reference);
				}
			}

			// Updates database
			sourceitem.updateDatabase(true);
			if ((targetitem != sourceitem) && (targetitem != null))
			{
				targetitem.updateDatabase();
			}

			if (sourceitem.isAugmented())
			{
				sourceitem.getAugmentation().removeBonus(actor);
			}

			refreshWeight();
			target.refreshWeight();
		}

		return targetitem;
	}

	/**
	 * @param reference : Object Object referencing current action like NPC selling item or previous item in transformation
	 * @return Item corresponding to the destroyed item or the updated item in inventory
	 */
	public Item destroyItem(ItemProcessType process, Item item, Player actor, Object reference)
	{
		return destroyItem(process, item, item.getCount(), actor, reference);
	}

	/**
	 * @param reference : Object Object referencing current action like NPC selling item or previous item in transformation
	 * @return Item corresponding to the destroyed item or the updated item in inventory
	 */
	public Item destroyItem(ItemProcessType process, Item item, long count, Player actor, Object reference)
	{
		synchronized (item)
		{
			// Adjust item quantity
			if (item.getCount() > count)
			{
				item.changeCount(process, -count, actor, reference);
				item.setLastChange(Item.MODIFIED);
				refreshWeight();
			}
			else
			{
				if (item.getCount() < count)
				{
					return null;
				}

				final boolean removed = removeItem(item);
				if (!removed)
				{
					return null;
				}

				ItemManager.destroyItem(process, item, actor, reference);
				item.updateDatabase();
				refreshWeight();

				item.stopAllTasks();
			}
		}

		return item;
	}

"""

DROP = """\
	public Item dropItem(ItemProcessType process, Item item, Player actor, Object reference)
	{
		if (item == null)
		{
			return null;
		}

		synchronized (item)
		{
			if (!_items.contains(item))
			{
				return null;
			}

			removeItem(item);
			item.setOwnerId(process, 0, actor, reference);
			item.setItemLocation(ItemLocation.VOID);
			item.setLastChange(Item.REMOVED);

			item.updateDatabase();
			refreshWeight();
		}

		return item;
	}

	/**
	 * @param reference : Object Object referencing current action like NPC selling item or previous item in transformation
	 * @return Item corresponding to the destroyed item or the updated item in inventory
	 */
	public Item dropItem(ItemProcessType process, int objectId, long count, Player actor, Object reference)
	{
		Item item = getItemByObjectId(objectId);
		if (item == null)
		{
			return null;
		}

		synchronized (item)
		{
			if (!_items.contains(item))
			{
				return null;
			}

			// Adjust item quantity and create new instance to drop.
			// Directly drop entire item.
			if (item.getCount() > count)
			{
				item.changeCount(process, -count, actor, reference);
				item.setLastChange(Item.MODIFIED);
				item.updateDatabase();

				final Item newItem = ItemManager.createItem(process, item.getId(), count, actor, reference);
				newItem.updateDatabase();
				refreshWeight();
				return newItem;
			}
		}

		return dropItem(process, item, actor, reference);
	}
"""

BAG_PURSE = """\

	public Item getAdenaInstance()
	{
		return _adena;
	}

	@Override
	public long getAdena()
	{
		return _adena != null ? _adena.getCount() : 0;
	}

	public Item getAncientAdenaInstance()
	{
		return _ancientAdena;
	}

	public long getAncientAdena()
	{
		return (_ancientAdena != null) ? _ancientAdena.getCount() : 0;
	}

	/**
"""

BAG_MOVES = """\
	@Override
	public Item transferItem(ItemProcessType process, int objectId, long count, ItemContainer target, Player actor, Object reference)
	{
		final Item item = super.transferItem(process, objectId, count, target, actor, reference);

		if ((_adena != null) && ((_adena.getCount() <= 0) || (_adena.getOwnerId() != getOwnerId())))
		{
			_adena = null;
		}

		if ((_ancientAdena != null) && ((_ancientAdena.getCount() <= 0) || (_ancientAdena.getOwnerId() != getOwnerId())))
		{
			_ancientAdena = null;
		}

		// Notify to scripts
		if (EventDispatcher.getInstance().hasListener(EventType.ON_PLAYER_ITEM_TRANSFER, item.getTemplate()))
		{
			EventDispatcher.getInstance().notifyEventAsync(new OnPlayerItemTransfer(actor, item, target), item.getTemplate());
		}

		return item;
	}

	/**
	 * @param reference : Object Object referencing current action like NPC selling item or previous item in transformation
	 * @return Item corresponding to the destroyed item or the updated item in inventory
	 */
	@Override
	public Item destroyItem(ItemProcessType process, Item item, Player actor, Object reference)
	{
		return destroyItem(process, item, item.getCount(), actor, reference);
	}

	/**
	 * @param reference : Object Object referencing current action like NPC selling item or previous item in transformation
	 * @return Item corresponding to the destroyed item or the updated item in inventory
	 */
	@Override
	public Item destroyItem(ItemProcessType process, Item item, long count, Player actor, Object reference)
	{
		final Item destroyedItem = super.destroyItem(process, item, count, actor, reference);

		if ((_adena != null) && (_adena.getCount() <= 0))
		{
			_adena = null;
		}

		if ((_ancientAdena != null) && (_ancientAdena.getCount() <= 0))
		{
			_ancientAdena = null;
		}

		// Notify to scripts
		if ((destroyedItem != null) && EventDispatcher.getInstance().hasListener(EventType.ON_PLAYER_ITEM_DESTROY, destroyedItem.getTemplate()))
		{
			EventDispatcher.getInstance().notifyEventAsync(new OnPlayerItemDestroy(actor, destroyedItem), destroyedItem.getTemplate());
		}

		return destroyedItem;
	}

	/**
	 * @param reference : Object Object referencing current action like NPC selling item or previous item in transformation
	 * @return Item corresponding to the destroyed item or the updated item in inventory
	 */
	@Override
	public Item destroyItem(ItemProcessType process, int objectId, long count, Player actor, Object reference)
	{
		final Item item = getItemByObjectId(objectId);
		return item == null ? null : destroyItem(process, item, count, actor, reference);
	}

	/**
	 * @param reference : Object Object referencing current action like NPC selling item or previous item in transformation
	 * @return Item corresponding to the destroyed item or the updated item in inventory
	 */
	@Override
	public Item destroyItemByItemId(ItemProcessType process, int itemId, long count, Player actor, Object reference)
	{
		// Attempt to find non equipped items.
		Item destroyItem = null;
		final Collection<Item> items = getAllItemsByItemId(itemId);
		for (Item item : items)
		{
			destroyItem = item;
			if (!destroyItem.isEquipped())
			{
				break;
			}
		}

		// No item found.
		if (destroyItem == null)
		{
			return null;
		}

		// Support destroying multiple non stackable items.
		if (!destroyItem.isStackable() && (count > 1))
		{
			if (getInventoryItemCount(itemId, -1, false) >= count)
			{
				final InventoryUpdate iu = new InventoryUpdate();
				long destroyed = 0;
				for (Item item : items)
				{
					if (!item.isEquipped() && (destroyItem(process, item, 1, actor, reference) != null))
					{
						iu.addRemovedItem(item);
						if (++destroyed == count)
						{
							_owner.sendInventoryUpdate(iu);
							refreshWeight();
							return item;
						}
					}
				}
			}
			else
			{
				return null;
			}
		}

		// Single item or stackable.
		return destroyItem(process, destroyItem, count, actor, reference);
	}

	/**
	 * @param reference : Object Object referencing current action like NPC selling item or previous item in transformation
	 * @return Item corresponding to the destroyed item or the updated item in inventory
	 */
	@Override
	public Item dropItem(ItemProcessType process, Item item, Player actor, Object reference)
	{
		final Item droppedItem = super.dropItem(process, item, actor, reference);

		if ((_adena != null) && ((_adena.getCount() <= 0) || (_adena.getOwnerId() != getOwnerId())))
		{
			_adena = null;
		}

		if ((_ancientAdena != null) && ((_ancientAdena.getCount() <= 0) || (_ancientAdena.getOwnerId() != getOwnerId())))
		{
			_ancientAdena = null;
		}

		// Notify to scripts
		if ((droppedItem != null) && EventDispatcher.getInstance().hasListener(EventType.ON_PLAYER_ITEM_DROP, droppedItem.getTemplate()))
		{
			EventDispatcher.getInstance().notifyEventAsync(new OnPlayerItemDrop(actor, droppedItem, droppedItem.getLocation()), droppedItem.getTemplate());
		}

		return droppedItem;
	}

	/**
	 * @param reference : Object Object referencing current action like NPC selling item or previous item in transformation
	 * @return Item corresponding to the destroyed item or the updated item in inventory
	 */
	@Override
	public Item dropItem(ItemProcessType process, int objectId, long count, Player actor, Object reference)
	{
		final Item item = super.dropItem(process, objectId, count, actor, reference);

		if ((_adena != null) && ((_adena.getCount() <= 0) || (_adena.getOwnerId() != getOwnerId())))
		{
			_adena = null;
		}

		if ((_ancientAdena != null) && ((_ancientAdena.getCount() <= 0) || (_ancientAdena.getOwnerId() != getOwnerId())))
		{
			_ancientAdena = null;
		}

		// Notify to scripts
		if ((item != null) && EventDispatcher.getInstance().hasListener(EventType.ON_PLAYER_ITEM_DROP, item.getTemplate()))
		{
			EventDispatcher.getInstance().notifyEventAsync(new OnPlayerItemDrop(actor, item, item.getLocation()), item.getTemplate());
		}

		return item;
	}

	/**
"""

BAG_REMOVE = """\
	protected boolean removeItem(Item item)
	{
		// Removes any reference to the item from Shortcut bar.
		_owner.removeItemFromShortcut(item.getObjectId());

		// Removes active Enchant Scroll.
		if (item.getObjectId() == _owner.getActiveEnchantItemId())
		{
			_owner.setActiveEnchantItemId(Player.ID_NONE);
		}

		if (item.getId() == ADENA_ID)
		{
			_adena = null;
		}
		else if (item.getId() == ANCIENT_ADENA_ID)
		{
			_ancientAdena = null;
		}

		if (item.isQuestItem())
		{
			_questItemSize.decrementAndGet();
		}

		return super.removeItem(item);
	}

"""

WALLET = """\
	public void addAdena(ItemProcessType process, long count, WorldObject reference, boolean sendMessage)
	{
		final long currentAdena = _inventory.getAdena();
		final long limitRemaining = PlayerConfig.MAX_ADENA - currentAdena;
		final long amountToAdd = count;

		if (count > limitRemaining)
		{
			count = limitRemaining;
		}

		if (sendMessage)
		{
			if ((count == 0) && (amountToAdd > 0))
			{
				// Failed adding adena.
				final SystemMessage sm = new SystemMessage(SystemMessageId.YOU_HAVE_FAILED_TO_EARN_S1_ADENA);
				sm.addLong(amountToAdd);
				sendPacket(sm);
			}
			else
			{
				// Inform player how much adena they received.
				final SystemMessage sm = new SystemMessage(SystemMessageId.YOU_HAVE_EARNED_S1_ADENA);
				sm.addLong(count);
				sendPacket(sm);
			}
		}

		if (count > 0)
		{
			_inventory.addAdena(process, count, this, reference);

			// Send update packet.
			if (count == getAdena())
			{
				sendItemList(false);
			}
			else
			{
				final InventoryUpdate iu = new InventoryUpdate();
				iu.addModifiedItem(_inventory.getAdenaInstance());
				sendInventoryUpdate(iu);
			}
		}

		// If the player has reached the adena limit, inform them.
		if ((_inventory.getAdena() == PlayerConfig.MAX_ADENA) && sendMessage)
		{
			sendPacket(SystemMessageId.YOU_HAVE_EXCEEDED_YOUR_OUT_OF_POCKET_ADENA_LIMIT);
		}
	}

	/**
	 * @param sendMessage : boolean Specifies whether to send message to Client about this action
	 * @return boolean informing if the action was successful
	 */
	public boolean reduceAdena(ItemProcessType process, long count, WorldObject reference, boolean sendMessage)
	{
		if (count > _inventory.getAdena())
		{
			if (sendMessage)
			{
				sendPacket(SystemMessageId.YOU_DO_NOT_HAVE_ENOUGH_ADENA);
			}

			return false;
		}

		if (count > 0)
		{
			// The destroyed item is kept, spending the whole stack clears the inventory adena instance.
			final Item adenaItem = _inventory.destroyItemByItemId(process, Inventory.ADENA_ID, count, this, reference);
			if (adenaItem == null)
			{
				return false;
			}

			// Send update packet.
			final InventoryUpdate iu = new InventoryUpdate();
			if (adenaItem.getCount() > 0)
			{
				iu.addModifiedItem(adenaItem);
			}
			else
			{
				iu.addRemovedItem(adenaItem);
			}

			sendInventoryUpdate(iu);

			if (sendMessage)
			{
				final SystemMessage sm = new SystemMessage(SystemMessageId.S1_ADENA_DISAPPEARED);
				sm.addLong(count);
				sendPacket(sm);
			}
		}

		return true;
	}

	/**
	 * @param reference : WorldObject Object referencing current action like NPC selling item or previous item in transformation
	 * @param sendMessage : boolean Specifies whether to send message to Client about this action
	 */
	public void addAncientAdena(ItemProcessType process, long count, WorldObject reference, boolean sendMessage)
	{
		if (sendMessage)
		{
			final SystemMessage sm = new SystemMessage(SystemMessageId.YOU_HAVE_EARNED_S2_S1_S);
			sm.addItemName(Inventory.ANCIENT_ADENA_ID);
			sm.addLong(count);
			sendPacket(sm);
		}

		if (count <= 0)
		{
			return;
		}

		_inventory.addAncientAdena(process, count, this, reference);

		final InventoryUpdate iu = new InventoryUpdate();
		iu.addItem(_inventory.getAncientAdenaInstance());
		sendInventoryUpdate(iu);
	}

	/**
	 * @param sendMessage : boolean Specifies whether to send message to Client about this action
	 * @return boolean informing if the action was successful
	 */
	public boolean reduceAncientAdena(ItemProcessType process, long count, WorldObject reference, boolean sendMessage)
	{
		if (count > _inventory.getAncientAdena())
		{
			if (sendMessage)
			{
				sendPacket(SystemMessageId.YOU_DO_NOT_HAVE_ENOUGH_ADENA);
			}

			return false;
		}

		if (count > 0)
		{
			if (!_inventory.reduceAncientAdena(process, count, this, reference))
			{
				return false;
			}

			final Item ancientAdenaItem = _inventory.getAncientAdenaInstance();
			final InventoryUpdate iu = new InventoryUpdate();
			iu.addItem(ancientAdenaItem);
			sendInventoryUpdate(iu);

			if (sendMessage)
			{
				final SystemMessage sm;
				if (count > 1)
				{
					sm = new SystemMessage(SystemMessageId.S2_S1_HAS_DISAPPEARED);
					sm.addItemName(Inventory.ANCIENT_ADENA_ID);
					sm.addLong(count);
				}
				else
				{
					sm = new SystemMessage(SystemMessageId.S1_HAS_DISAPPEARED);
					sm.addItemName(Inventory.ANCIENT_ADENA_ID);
				}

				sendPacket(sm);
			}
		}

		return true;
	}

	/**
	 * Adds item to inventory and send a Server->Client InventoryUpdate packet to the Player.
"""

GIVE = """\

			// Add the item to inventory.
			final Item newitem = _inventory.addItem(process, item, this, reference);

			// Send inventory update packet.
			final InventoryUpdate playerIU = new InventoryUpdate();
			playerIU.addItem(newitem);
			sendInventoryUpdate(playerIU);

			// Update current load as well.
			final StatusUpdate su = new StatusUpdate(this);
			su.addAttribute(StatusUpdate.CUR_LOAD, getCurrentLoad());
			sendPacket(su);

			// If over capacity, drop the item.
			if (!isGM() && !_inventory.validateCapacity(0, item.isQuestItem()) && newitem.isDropable() && (!newitem.isStackable() || (newitem.getLastChange() != Item.MODIFIED)))
			{
				org.l2jmobius.gameserver.managers.phantom.PhantomHunterLoot.overflowDrop(this, ItemProcessType.DROP, newitem, null, true, true, process); // L2Hub: лут охотника — в сумку до разгрузки.
			}
			else if (CursedWeaponsManager.getInstance().isCursed(newitem.getId()))
			{
				CursedWeaponsManager.getInstance().activate(this, newitem);
			}

"""

CREATE = """\
			{
				// Add the item to inventory.
				final Item createdItem = _inventory.addItem(process, itemId, count, this, reference);
				if (enchantLevel > -1)
				{
					createdItem.setEnchantLevel(enchantLevel);

					// Update with an InventoryUpdate that has the new enchant value.
					final InventoryUpdate playerIU = new InventoryUpdate();
					if (createdItem.isStackable() && (createdItem.getCount() > count))
					{
						playerIU.addModifiedItem(createdItem);
					}
					else
					{
						playerIU.addNewItem(createdItem);
					}
					sendInventoryUpdate(playerIU);
				}

				// If over capacity, drop the item.
				if (!isGM() && !_inventory.validateCapacity(0, item.isQuestItem()) && createdItem.isDropable() && (!createdItem.isStackable() || (createdItem.getLastChange() != Item.MODIFIED)))
				{
					org.l2jmobius.gameserver.managers.phantom.PhantomHunterLoot.overflowDrop(this, ItemProcessType.DROP, createdItem, null, true, process); // L2Hub: лут охотника — в сумку до разгрузки.
				}
				else if (CursedWeaponsManager.getInstance().isCursed(createdItem.getId()))
				{
					CursedWeaponsManager.getInstance().activate(this, createdItem);
				}
"""

ARROWS = """\
	protected void reduceArrowCount(boolean bolts)
	{
		final Item arrows = _inventory.getPaperdollItem(Inventory.PAPERDOLL_LHAND);
		if (arrows == null)
		{
			_inventory.unEquipItemInSlot(Inventory.PAPERDOLL_LHAND);
			if (bolts)
			{
				_boltItem = null;
			}
			else
			{
				_arrowItem = null;
			}

			sendItemList(false);
			return;
		}

		// Adjust item quantity
		if (arrows.getCount() > 1)
		{
			synchronized (arrows)
			{
				arrows.changeCount(null, -1, this, null);
				arrows.setLastChange(Item.MODIFIED);
				_inventory.refreshWeight();
			}
		}
		else
		{
			// Destroy entire item and save to database.
			_inventory.destroyItem(ItemProcessType.NONE, arrows, this, null);
			_inventory.unEquipItemInSlot(Inventory.PAPERDOLL_LHAND);
			if (bolts)
			{
				_boltItem = null;
			}
			else
			{
				_arrowItem = null;
			}

			sendItemList(false);
			return;
		}

		final InventoryUpdate iu = new InventoryUpdate();
		iu.addModifiedItem(arrows);
		sendInventoryUpdate(iu);
	}
"""

TRADE = """\
		if (!playerInventory.validateCapacity(slots))
		{
			player.sendPacket(SystemMessageId.YOUR_INVENTORY_IS_FULL);
			return 1;
		}

		if (!playerInventory.reduceAdena(ItemProcessType.BUY, totalPrice, player, _owner))
		{
			player.sendPacket(SystemMessageId.YOU_DO_NOT_HAVE_ENOUGH_ADENA);
			return 1;
		}

		// Prepare inventory update packets.
		final InventoryUpdate ownerIU = new InventoryUpdate();
		final InventoryUpdate playerIU = new InventoryUpdate();
		final Item adenaItem = playerInventory.getAdenaInstance();
		playerIU.addItem(adenaItem);
		ownerInventory.addAdena(ItemProcessType.SELL, totalPrice, _owner, player);

		// ownerIU.addItem(ownerInventory.getAdenaInstance());
		boolean ok = true;

		// Transfer items
		for (RequestTrade item : items)
		{
			if (item.getCount() == 0)
			{
				continue;
			}

			// Check if requested item is available for manipulation.
			final Item oldItem = _owner.checkItemManipulation(item.getObjectId(), item.getCount(), "sell");
			if (oldItem == null)
			{
				// Should not happens - validation already done.
				lock();
				ok = false;
				break;
			}

			// Proceed with item transfer.
			final Item newItem = ownerInventory.transferItem(ItemProcessType.TRANSFER, item.getObjectId(), item.getCount(), playerInventory, _owner, player);
			if (newItem == null)
			{
				ok = false;
				break;
			}

			removeItem(item.getObjectId(), -1, item.getCount());

			// Add changes to inventory update packets.
			if ((oldItem.getCount() > 0) && (oldItem != newItem))
			{
				ownerIU.addModifiedItem(oldItem);
			}
			else
			{
				ownerIU.addRemovedItem(oldItem);
			}

			if (newItem.getCount() > item.getCount())
			{
				playerIU.addModifiedItem(newItem);
			}
			else
			{
				playerIU.addNewItem(newItem);
			}

			final String msg = "куплено";
			player.sendPacket(msg);
		}

		// Send inventory update packet.
		_owner.sendInventoryUpdate(ownerIU);
		player.sendInventoryUpdate(playerIU);
		return ok ? 0 : 2;
	}

	/**
	 * Sell items to this PrivateStore list
	 * @param player
	 * @param items
	 * @return : boolean true if success
	 */
	public synchronized boolean privateStoreSell(Player player, RequestTrade[] items)
	{
		if (_locked || !_owner.isOnline() || !player.isOnline())
		{
			return false;
		}

		boolean ok = false;

		final PlayerInventory ownerInventory = _owner.getInventory();
		final PlayerInventory playerInventory = player.getInventory();

		// Prepare inventory update packet.
		final InventoryUpdate ownerIU = new InventoryUpdate();
		final InventoryUpdate playerIU = new InventoryUpdate();
		long totalPrice = 0;
		for (RequestTrade item : items)
		{
			// Searching item in tradelist using itemId.
			boolean found = false;
			for (TradeItem ti : _items)
			{
				if (ti.getItem().getId() == item.getItemId())
				{
					// Price should be the same.
					if (ti.getPrice() == item.getPrice())
					{
						// If requesting more than available - decrease count.
						if (ti.getCount() < item.getCount())
						{
							item.setCount(ti.getCount());
						}

						found = item.getCount() > 0;
					}
					break;
				}
			}

			// Not found any item in the tradelist with same itemId and price.
			// Maybe another player already sold this item?
			if (!found)
			{
				continue;
			}

			// Check for overflow in the single item.
			if ((MAX_ADENA / item.getCount()) < item.getPrice())
			{
				lock();
				break;
			}

			final long _totalPrice = totalPrice + (item.getCount() * item.getPrice());

			// Check for overflow of the total price.
			if ((MAX_ADENA < _totalPrice) || (_totalPrice < 0))
			{
				lock();
				break;
			}

			if (ownerInventory.getAdena() < _totalPrice)
			{
				continue;
			}

			// Check if requested item is available for manipulation.
			int objectId = item.getObjectId();
			Item oldItem = player.checkItemManipulation(objectId, item.getCount(), "sell");
			// private store - buy use same objectId for buying several non-stackable items
			if (oldItem == null)
			{
				// searching other items using same itemId
				oldItem = playerInventory.getItemByItemId(item.getItemId());
				if (oldItem == null)
				{
					continue;
				}

				objectId = oldItem.getObjectId();
				oldItem = player.checkItemManipulation(objectId, item.getCount(), "sell");
				if (oldItem == null)
				{
					continue;
				}
			}

			if (oldItem.getId() != item.getItemId())
			{
				PunishmentManager.handleIllegalPlayerAction(player, player + " is cheating with sell items", GeneralConfig.DEFAULT_PUNISH);
				return false;
			}

			if (!oldItem.isTradeable())
			{
				continue;
			}

			// Proceed with item transfer.
			final Item newItem = playerInventory.transferItem(ItemProcessType.TRANSFER, objectId, item.getCount(), ownerInventory, player, _owner);
			if (newItem == null)
			{
				continue;
			}

			removeItem(-1, item.getItemId(), item.getCount());
			ok = true;

			// Increase total price only after successful transaction.
			totalPrice = _totalPrice;

			// Add changes to inventory update packets.
			if ((oldItem.getCount() > 0) && (oldItem != newItem))
			{
				playerIU.addModifiedItem(oldItem);
			}
			else
			{
				playerIU.addRemovedItem(oldItem);
			}

			if (newItem.getCount() > item.getCount())
			{
				ownerIU.addModifiedItem(newItem);
			}
			else
			{
				ownerIU.addNewItem(newItem);
			}

			final String msg = "куплено";
			player.sendPacket(msg);
		}

		if (totalPrice > 0)
		{
			// Transfer adena
			if (totalPrice > ownerInventory.getAdena())
			{
				// should not happens, just a precaution
				return false;
			}

			final Item adenaItem = ownerInventory.getAdenaInstance();
			ownerInventory.reduceAdena(ItemProcessType.BUY, totalPrice, _owner, player);
			ownerIU.addItem(adenaItem);
			playerInventory.addAdena(ItemProcessType.SELL, totalPrice, player, _owner);
			playerIU.addItem(playerInventory.getAdenaInstance());
		}

		if (ok)
		{
			// Send inventory update packet.
			_owner.sendInventoryUpdate(ownerIU);
			player.sendInventoryUpdate(playerIU);
		}

		return ok;
	}
"""

EXCHANGE = """\
	/**
	 * Transfers all TradeItems from inventory to partner
	 * @param partner
	 * @param ownerIU
	 * @param partnerIU
	 * @return
	 */
	private boolean TransferItems(Player partner, InventoryUpdate ownerIU, InventoryUpdate partnerIU)
	{
		for (TradeItem titem : _items)
		{
			final Item oldItem = _owner.getInventory().getItemByObjectId(titem.getObjectId());
			if (oldItem == null)
			{
				return false;
			}

			final Item newItem = _owner.getInventory().transferItem(ItemProcessType.TRANSFER, titem.getObjectId(), titem.getCount(), partner.getInventory(), _owner, _partner);
			if (newItem == null)
			{
				return false;
			}

			// Add changes to inventory update packets.
			if (ownerIU != null)
			{
				if ((oldItem.getCount() > 0) && (oldItem != newItem))
				{
					ownerIU.addModifiedItem(oldItem);
				}
				else
				{
					ownerIU.addRemovedItem(oldItem);
				}
			}

			if (partnerIU != null)
			{
				if (newItem.getCount() > titem.getCount())
				{
					partnerIU.addModifiedItem(newItem);
				}
				else
				{
					partnerIU.addNewItem(newItem);
				}
			}
		}

		return true;
	}

	/**
	 * @param partner
	 * @return items slots count
	 */
	private int countItemsSlots(Player partner)
	{
		int slots = 0;
		for (TradeItem item : _items)
		{
			if (item == null)
			{
				continue;
			}

			final ItemTemplate template = ItemData.getInstance().getTemplate(item.getItem().getId());
			if (template == null)
			{
				continue;
			}

			if (!template.isStackable())
			{
				slots += item.getCount();
			}
			else if (partner.getInventory().getItemByItemId(item.getItem().getId()) == null)
			{
				slots++;
			}
		}

		return slots;
	}

	/**
	 * @return the weight of items in tradeList
	 */
	private int calcItemsWeight()
	{
		long weight = 0;
		for (TradeItem item : _items)
		{
			if (item == null)
			{
				continue;
			}

			final ItemTemplate template = ItemData.getInstance().getTemplate(item.getItem().getId());
			if (template == null)
			{
				continue;
			}

			weight += item.getCount() * template.getWeight();
		}

		return (int) Math.min(weight, Integer.MAX_VALUE);
	}

	/**
	 * Proceeds with trade
	 * @param partnerList
	 */
	private void doExchange(TradeList partnerList)
	{
		boolean success = false;

		// Check weight and slots.
		if (!getOwner().getInventory().validateWeight(partnerList.calcItemsWeight()) || !partnerList.getOwner().getInventory().validateWeight(calcItemsWeight()))
		{
			partnerList.getOwner().sendPacket(SystemMessageId.YOU_HAVE_EXCEEDED_THE_WEIGHT_LIMIT);
			_owner.sendPacket(SystemMessageId.YOU_HAVE_EXCEEDED_THE_WEIGHT_LIMIT);
		}
		else if (!getOwner().getInventory().validateCapacity(partnerList.countItemsSlots(getOwner())) || !partnerList.getOwner().getInventory().validateCapacity(countItemsSlots(partnerList.getOwner())))
		{
			partnerList.getOwner().sendPacket(SystemMessageId.YOUR_INVENTORY_IS_FULL);
			_owner.sendPacket(SystemMessageId.YOUR_INVENTORY_IS_FULL);
		}
		else
		{
			// Prepare inventory update packet.
			final InventoryUpdate ownerIU = new InventoryUpdate();
			final InventoryUpdate partnerIU = new InventoryUpdate();

			// Transfer items
			partnerList.TransferItems(_owner, partnerIU, ownerIU);
			TransferItems(partnerList.getOwner(), ownerIU, partnerIU);
			_owner.sendInventoryUpdate(ownerIU);
			_partner.sendInventoryUpdate(partnerIU);

			// The client drops part of the update when the trade window closes, so the full list is sent as well.
			_owner.sendItemList(false);
			_partner.sendItemList(false);

			// Update current load as well.
			StatusUpdate playerSU = new StatusUpdate(_owner);
			playerSU.addAttribute(StatusUpdate.CUR_LOAD, _owner.getCurrentLoad());
			_owner.sendPacket(playerSU);
			playerSU = new StatusUpdate(_partner);
			playerSU.addAttribute(StatusUpdate.CUR_LOAD, _partner.getCurrentLoad());
			_partner.sendPacket(playerSU);

			success = true;
		}

		// Finish the trade
		partnerList.getOwner().onTradeFinish(success);
		_owner.onTradeFinish(success);
	}

	/**
	 * Buy items from this PrivateStore list
	 * @param player
"""


NPC_SALE = """\
		long totalPrice = 0;

		// Proceed the sell
		for (UniqueItemHolder i : _items)
		{
			final Item item = player.checkItemManipulation(i.getObjectId(), i.getCount(), "sell");
			if ((item == null) || (!item.isSellable()))
			{
				continue;
			}

			final long price = item.getReferencePrice() / 2;
			totalPrice += price * i.getCount();
			if (((MAX_ADENA / i.getCount()) < price) || (totalPrice > MAX_ADENA))
			{
				player.sendPacket(SystemMessageId.YOU_HAVE_EXCEEDED_YOUR_OUT_OF_POCKET_ADENA_LIMIT);
				return;
			}

			if (GeneralConfig.ALLOW_REFUND)
			{
				player.getInventory().transferItem(ItemProcessType.TRANSFER, i.getObjectId(), i.getCount(), player.getRefund(), player, merchant);
			}
			else
			{
				player.getInventory().destroyItem(ItemProcessType.SELL, i.getObjectId(), i.getCount(), player, merchant);
			}
		}

"""

STUBS = r"""
class Race {
    /** Чужой поток доходит до конца либо до монитора или замка сумки, который держит проверяемый код. */
    static Thread start(Runnable work) {
        Thread thread = new Thread(work);
        thread.setDaemon(true);
        thread.start();
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (thread.isAlive() && (thread.getState() != Thread.State.BLOCKED) && (thread.getState() != Thread.State.WAITING)) {
            assert System.nanoTime() < limit : thread.getState();
            Thread.yield();
        }
        return thread;
    }
    static void join(Thread thread) {
        try {thread.join(20000);} catch (InterruptedException e) {throw new AssertionError(e);}
        assert !thread.isAlive();
    }
    static void equal(Object got, Object want) {assert got.equals(want) : got + " != " + want;}
}
record UniqueItemHolder(int id, int objectId, long count) {
    int getObjectId() {return objectId;}
    long getCount() {return count;}
}
class RequestTrade {
    final int objectId, itemId;
    final long price;
    long count;
    RequestTrade(int objectId, int itemId, long count, long price) {this.objectId = objectId; this.itemId = itemId; this.count = count; this.price = price;}
    int getObjectId() {return objectId;}
    int getItemId() {return itemId;}
    long getCount() {return count;}
    void setCount(long value) {count = value;}
    long getPrice() {return price;}
}
record TradeItem(int id, long price, long count, int objectId) {
    TradeItem(int id, long price, long count) {this(id, price, count, 0);}
    int getObjectId() {return objectId;}
    TradeItem getItem() {return this;}
    int getId() {return id;}
    long getPrice() {return price;}
    long getCount() {return count;}
}
enum ItemProcessType {NONE, TRANSFER, SELL, BUY, REFUND, PICKUP, FEE, DROP, REWARD}
enum ItemLocation {VOID, INVENTORY, REFUND}
class GeneralConfig {static boolean ALLOW_REFUND = true; static final boolean MULTIPLE_ITEM_DROP = false; static final Object DEFAULT_PUNISH = null;}
enum SystemMessageId {YOU_HAVE_EXCEEDED_YOUR_OUT_OF_POCKET_ADENA_LIMIT, YOU_DO_NOT_HAVE_ENOUGH_ADENA, YOU_HAVE_FAILED_TO_EARN_S1_ADENA,
    YOU_HAVE_EARNED_S1_ADENA, S1_ADENA_DISAPPEARED, YOU_HAVE_EARNED_S2_S1_S, S2_S1_HAS_DISAPPEARED, S1_HAS_DISAPPEARED,
    YOU_HAVE_EXCEEDED_THE_WEIGHT_LIMIT, YOUR_INVENTORY_IS_FULL}
class PunishmentManager {static void handleIllegalPlayerAction(Player player, String text, Object punish) {player.punished = true;}}
class SystemMessage {
    SystemMessage(Object id) {}
    void addLong(long value) {}
    void addItemName(int id) {}
}
class WorldObject {}
class Npc extends WorldObject {int getId() {return 1;}}
class ActionFailed {static final Object STATIC_PACKET = "failed";}
class StatusUpdate {
    static final int CUR_LOAD = 0;
    StatusUpdate(Player player) {}
    void addAttribute(int id, int value) {}
}
class PhantomHunterLoot {static void overflowDrop(Player player, ItemProcessType drop, Item item, Object reference, Object... rest) {item.getId();}}
class CursedWeaponsManager {
    static CursedWeaponsManager getInstance() {return new CursedWeaponsManager();}
    boolean isCursed(int id) {return false;}
    void activate(Player player, Item item) {}
}
class PlayerConfig {static final long MAX_ADENA = Item.MAX_ADENA;}
class PhantomStoreSafety implements AutoCloseable {
    static final Set<Player> FROZEN = ConcurrentHashMap.newKeySet();
    static volatile Runnable onGuard;
    static boolean frozen(Player player) {return FROZEN.contains(player);}
    static void freeze(Player player) {FROZEN.add(player);}
    static PhantomStoreSafety reserve(Player first, Player second) {return new PhantomStoreSafety();}
    public void close() {}
    /** Как в модуле: сумку закрываем без ожидания. */
    static class Guard implements AutoCloseable {
        final List<Lock> locks = new ArrayList<>();
        Guard() {Item.once(onGuard, () -> onGuard = null);}
        boolean hold(Player player) {
            if (player == null) {return true;}
            Lock lock = player.bag.lock.writeLock();
            return lock.tryLock() && locks.add(lock);
        }
        public void close() {locks.forEach(Lock::unlock);}
    }
}
class InventoryUpdate {
    /** Которая по счёту запись в пакет сорвётся. */
    static int failAt;
    void addItem(Item item) {
        item.getObjectId();
        if ((failAt > 0) && (--failAt == 0)) {throw new IllegalStateException("пакет");}
    }
    void addNewItem(Item item) {addItem(item);}
    void addModifiedItem(Item item) {addItem(item);}
    void addRemovedItem(Item item) {addItem(item);}
}
class ItemTemplate {
    static final Set<Integer> SINGLE = new HashSet<>();
    final boolean stackable;
    ItemTemplate(boolean stackable) {this.stackable = stackable;}
    boolean isStackable() {return stackable;}
    int getDefaultEnchantLevel() {return 0;}
    int getWeight() {return 1;}
    String getName() {return "вещь";}
    boolean isQuestItem() {return false;}
    int getTime() {return -1;}
    int getDuration() {return -1;}
}
class ItemData {
    static ItemData getInstance() {return new ItemData();}
    ItemTemplate getTemplate(int id) {return new ItemTemplate(!ItemTemplate.SINGLE.contains(id));}
}
class ItemManager {
    static final AtomicInteger IDS = new AtomicInteger(1000);
    static Item createItem(ItemProcessType process, int id, long count, Player actor, Object reference) {
        return new Item(id, IDS.incrementAndGet(), count, true, 20);
    }
    static void destroyItem(ItemProcessType process, Item item, Player actor, Object reference) {
        synchronized (item) {
            item.setCount(0);
            item.setOwnerId(0);
        }
    }
}
class Augmentation {
    void removeBonus(Player player) {}
    void applyBonus(Player player) {}
    int getAugmentationId() {return 1;}
}
class Item {
    static final int ADDED = 1, MODIFIED = 2, REMOVED = 3, ADENA_ID = 57;
    static volatile java.util.function.Consumer<Item> onStore = item -> {};
    static final long MAX_ADENA = 99900000000L;
    final int _itemId, objectId, price;
    final boolean stackable;
    boolean _storedInDb;
    int owner;
    volatile Runnable onPrice = () -> {}, onSet, onSpend, onRemove, onCount;
    /** Чужой поток входит после этого по счёту чтения количества. */
    volatile int countReads = 1;
/*fields*/
    Item(int id, int objectId, long count, boolean stackable, int price) {
        this._itemId = id; this.objectId = objectId; this.stackable = stackable; this.price = price;
        setCount(count);
    }
/*count*/
    static void once(Runnable work, Runnable forget) {
        if (work != null) {
            forget.run();
            work.run();
        }
    }
    void counted() {
        if ((onCount != null) && (--countReads == 0)) {once(onCount, () -> onCount = null);}
    }
    int getId() {return _itemId;}
    int getObjectId() {return objectId;}
    int getOwnerId() {return owner;}
    boolean isStackable() {return stackable;}
    boolean isSellable() {return true;}
    boolean isTradeable() {return true;}
    boolean isDropable() {return true;}
    int getLastChange() {return MODIFIED;}
    String getName() {return "вещь";}
    int getEnchantLevel() {return 0;}
    ItemTemplate getTemplate() {return new ItemTemplate(stackable);}
    boolean isQuestItem() {return false;}
    int getReferencePrice() {onPrice.run(); return price;}
    void setOwnerId(int id) {owner = id;}
    static Item restoreFromDb(int owner, java.sql.ResultSet row) throws java.sql.SQLException {
        Item item = new Item(row.getInt("item_id"), row.getInt("object_id"), row.getLong("count"), true, 20);
        item.owner = owner;
        return item;
    }
    void setOwnerId(ItemProcessType process, int id, Player actor, Object reference) {owner = id;}
    void setItemLocation(ItemLocation location) {}
    ItemLocation getItemLocation() {return ItemLocation.INVENTORY;}
    void setEnchantLevel(int level) {}
    void setLastChange(int change) {}
    boolean isEquipped() {return false;}
    int getLocationSlot() {return 0;}
    boolean setAugmentation(Augmentation bonus) {return true;}
    void updateDatabase() {onStore.accept(this);}
    void updateDatabase(boolean force) {onStore.accept(this);}
    void stopAllTasks() {}
    boolean isAugmented() {return false;}
    Augmentation getAugmentation() {return null;}
}
abstract class ItemContainer {
    static final java.util.logging.Logger LOGGER = java.util.logging.Logger.getLogger("test");
    final Set<Item> _items = ConcurrentHashMap.newKeySet();
    Item put(Item item) {
        _items.add(item);
        item.owner = getOwnerId();
        return item;
    }
    /** Всего предметов: гонка может оставить две стопки одного вида. */
    long total(int id) {return _items.stream().filter(x -> x.getId() == id).mapToLong(Item::getCount).sum();}
    Item getItemByObjectId(int id) {return _items.stream().filter(x -> x.objectId == id).findFirst().orElse(null);}
    Item getItemByItemId(int id) {return _items.stream().filter(x -> x.getId() == id).findFirst().orElse(null);}
    Collection<Item> getAllItemsByItemId(int id) {return _items.stream().filter(x -> x.getId() == id).toList();}
    long getInventoryItemCount(int id, int enchant, boolean equipped) {return total(id);}
    protected void addItem(Item item) {_items.add(item);}
    protected boolean removeItem(Item item) {return removed(item);}
    boolean removed(Item item) {return _items.remove(item);}
    abstract int getOwnerId();
    ItemLocation getBaseLocation() {return ItemLocation.INVENTORY;}
    void refreshWeight() {}
/*container*/
/*drop*/
}
class PlayerInventory extends ItemContainer {
    static final int ADENA_ID = 57, ANCIENT_ADENA_ID = 5575;
    final Player _owner;
    final ReentrantReadWriteLock _townDealLock = new ReentrantReadWriteLock(), lock = _townDealLock;
    final AtomicInteger _questItemSize = new AtomicInteger();
    volatile Item _adena, _ancientAdena;
    /** Перед передачей и сразу после неё, после чтения стопки адены, перед чтением стопки древней адены. */
    volatile Runnable onTransfer, onMoved, onAdena, onAncient;
    /** Вещь уже в сумке, поле со стопкой адены ещё не записано. */
    volatile Runnable onRemember;
    /** Как в PlayerInventory: при защищённой сделке берём вещь, уже записанную в базу. */
    interface Claim {Item take(PlayerInventory bag, ItemProcessType process, int id, long count);}
    static Claim claim = (bag, process, id, count) -> null;
    volatile Item worn;
    PlayerInventory(Player owner) {_owner = owner;}
    int getOwnerId() {return _owner.id;}
    Item getPaperdollItem(int slot) {return worn;}
    void unEquipItemInSlot(int slot) {worn = null;}
    boolean validateWeight(long weight) {return true;}
    boolean validateCapacityByItemId(int id, long count) {return true;}
    boolean validateWeightByItemId(int id, long count) {return true;}
    boolean validateCapacity(long slots) {return true;}
    boolean validateCapacity(long slots, boolean quest) {return true;}
    Player getOwner() {return _owner;}
    void updateDatabase() {_owner.onSave.run();}
    ReentrantReadWriteLock townDealLock() {return lock;}
    @Override Item put(Item item) {
        return super.put(remember(item));
    }
    Item remember(Item item) {
        Item.once(onRemember, () -> onRemember = null);
        if ((item != null) && (item.getId() == ADENA_ID) && !item.equals(_adena)) {_adena = item;}
        if ((item != null) && (item.getId() == ANCIENT_ADENA_ID) && !item.equals(_ancientAdena)) {_ancientAdena = item;}
        return item;
    }
    // Как в PlayerInventory: замок сумки, затем монитор вещи — обратный продаже порядок.
    @Override public Item addItem(ItemProcessType process, Item item, Player actor, Object reference) {
        lock.readLock().lock();
        try {return PhantomStoreSafety.frozen(_owner) ? null : remember(super.addItem(process, item, actor, reference));} finally {lock.readLock().unlock();}
    }
    @Override public Item addItem(ItemProcessType process, int id, long count, Player actor, Object reference) {
        lock.readLock().lock();
        try {
            if (PhantomStoreSafety.frozen(_owner)) {return null;}
            Item saved = claim.take(this, process, id, count);
            return remember(saved == null ? super.addItem(process, id, count, actor, reference) : super.addItem(process, saved, actor, reference));
        } finally {lock.readLock().unlock();}
    }
/*purse*/
/*moves*/
    void addAdena(ItemProcessType process, long count, Player actor, Object reference) {
        if (count > 0) {addItem(process, ADENA_ID, count, actor, reference);}
    }
    void addAncientAdena(ItemProcessType process, long count, Player actor, Object reference) {
        if (count > 0) {addItem(process, ANCIENT_ADENA_ID, count, actor, reference);}
    }
    boolean reduceAdena(ItemProcessType process, long count, Player actor, Object reference) {
        return (count > 0) && (destroyItemByItemId(process, ADENA_ID, count, actor, reference) != null);
    }
    boolean reduceAncientAdena(ItemProcessType process, long count, Player actor, Object reference) {
        return (count > 0) && (destroyItemByItemId(process, ANCIENT_ADENA_ID, count, actor, reference) != null);
    }
/*remove*/
}
class Inventory {
    static final int ADENA_ID = 57, ANCIENT_ADENA_ID = 5575, PAPERDOLL_LHAND = 7;
    static final long MAX_ADENA = Item.MAX_ADENA;
}
class PlayerRefund extends ItemContainer {int getOwnerId() {return 7;}}
class Player {
    static final int ID_NONE = 0;
    static final AtomicInteger IDS = new AtomicInteger(100);
    final int id = IDS.incrementAndGet();
    Runnable onSave = () -> {};
    boolean phantom;
    Item _boltItem, _arrowItem;
    final PlayerInventory bag = new PlayerInventory(this), _inventory = bag;
    final PlayerRefund refund = new PlayerRefund();
    final List<Object> sent = new ArrayList<>();
    Runnable onRefund = () -> {};
    volatile Runnable onCheck;
    boolean punished;
    PlayerInventory getInventory() {return bag;}
    PlayerRefund getRefund() {onRefund.run(); return refund;}
    long getAdena() {return bag.getAdena();}
    int getObjectId() {return id;}
    String getName() {return "игрок";}
    boolean isOnline() {return true;}
    boolean isGM() {return false;}
    int getCurrentLoad() {return 0;}
    void sendMessage(String text) {}
    boolean destroyItem(ItemProcessType process, Item item, Object reference, boolean message) {return bag.destroyItem(process, item, this, reference) != null;}
    boolean destroyItem(ItemProcessType process, Item item, long count, Object reference, boolean message) {return bag.destroyItem(process, item, count, this, reference) != null;}
    void broadcastUserInfo() {}
/*wallet*/
    void sendPacket(Object packet) {sent.add(packet);}
    void sendInventoryUpdate(InventoryUpdate update) {}
    void sendItemList(boolean open) {}
    /** Чем кончился прямой обмен: null — ещё идёт. */
    Boolean traded;
    Player partner;
    void onTradeFinish(boolean ok) {traded = ok;}
    void cancelActiveTrade() {traded = false; partner.traded = false;}
    /** Первое действие removeItem: стопка уже списывается, но ещё в сумке. */
    void removeItemFromShortcut(int objectId) {
        Item item = bag.getItemByObjectId(objectId);
        if (item != null) {Item.once(item.onRemove, () -> item.onRemove = null);}
    }
    int getActiveEnchantItemId() {return ID_NONE;}
    void setActiveEnchantItemId(int objectId) {}
    Item checkItemManipulation(int objectId, long count, String action) {
        Item item = bag.getItemByObjectId(objectId);
        if ((item == null) || (count > item.getCount())) {return null;}
        Item.once(onCheck, () -> onCheck = null);
        return item;
    }
}
"""
