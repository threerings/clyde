//
// $Id$
//
// Clyde library - tools for developing networked games
// Copyright (C) 2005-2012 Three Rings Design, Inc.
// http://code.google.com/p/clyde/
//
// Redistribution and use in source and binary forms, with or without modification, are permitted
// provided that the following conditions are met:
//
// 1. Redistributions of source code must retain the above copyright notice, this list of
//    conditions and the following disclaimer.
// 2. Redistributions in binary form must reproduce the above copyright notice, this list of
//    conditions and the following disclaimer in the documentation and/or other materials provided
//    with the distribution.
//
// THIS SOFTWARE IS PROVIDED BY THE AUTHOR ``AS IS'' AND ANY EXPRESS OR IMPLIED WARRANTIES,
// INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A
// PARTICULAR PURPOSE ARE DISCLAIMED.  IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR ANY DIRECT,
// INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED
// TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
// INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT
// LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
// SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.

package com.threerings.config;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import java.lang.reflect.Array;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.zip.CRC32C;
import java.util.zip.CheckedInputStream;

import javax.annotation.Nullable;

import com.google.common.base.Predicates;
import com.google.common.io.Closer;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;

import com.samskivert.util.ObserverList;
import com.samskivert.util.StringUtil;

import com.threerings.editor.EditorTypes;
import com.threerings.editor.Property;

import com.threerings.export.BinaryExporter;
import com.threerings.export.BinaryImporter;
import com.threerings.export.Exportable;
import com.threerings.export.Exporter;
import com.threerings.export.Importer;
import com.threerings.export.XMLExporter;
import com.threerings.export.XMLImporter;
import com.threerings.export.util.LazyOutputStream;
import com.threerings.util.Copyable;
import com.threerings.util.FunctionUtil;

import static com.threerings.ClydeLog.log;

/**
 * Contains a group of managed configurations, all of the same class.
 */
public class ConfigGroup<T extends ManagedConfig>
  implements Copyable, Exportable
{
  /**
   * A little helper for saving a group with DerivedConfigs in it.
   */
  public static class Data
    implements Exportable
  {
    /** The group's class. */
    public Class<? extends ManagedConfig> cclass;

    /** The raw configs. */
    public ManagedConfig[] array;

    /** Special Exportable magic method. */
    public void readFields (Importer in)
      throws IOException
    {
      in.defaultReadFields();
      // our ConfigGroup may do this, but we'd also like to have it done for other validation
      // and stripping tools!
      for (var elem : array) {
        if (elem instanceof DerivedConfig deri) deri.cclass = cclass;
      }
    }
  }

  private static class IdConfigGroup<T extends ManagedConfig> extends ConfigGroup<T>
  {
    protected IdConfigGroup (Class<T> clazz) { super(clazz); }

    public IdConfigGroup () { super(); }

    @Override
    public boolean hasIds ()
    {
      return true;
    }

    @Override
    public ManagedConfig getRawConfig (int id)
    {
      return _configsById.get(id);
    }

    @Override
    protected ManagedConfig insertConfig (ManagedConfig config)
    {
      var oldCfg = super.insertConfig(config);
      if (oldCfg instanceof IdConfig oldIdCfg && oldIdCfg.hasConfigId()) {
        _configsById.remove(oldIdCfg.getConfigId(), oldCfg);
      }
      if (config instanceof IdConfig idCfg && idCfg.hasConfigId()) {
        var other = _configsById.put(idCfg.getConfigId(), config);
        if (other != null) {
          log.warning("Config id collision", "group", _name, "id", idCfg.getConfigId(),
            "config", config.getName(), "other", other.getName());
          // but: nothing else, for now
        }
      }
      return oldCfg;
    }

    @Override
    protected ManagedConfig deleteConfig (ManagedConfig config)
    {
      var oldCfg = super.deleteConfig(config);
      if (oldCfg instanceof IdConfig oldIdCfg && oldIdCfg.hasConfigId()) {
        _configsById.remove(oldIdCfg.getConfigId(), oldCfg);
      }
      return oldCfg;
    }

    @Override
    protected void configUpdated (ManagedConfig config)
    {
      // also skips a replaced config, which addConfig() updates after inserting its replacement
      if (!(config instanceof IdConfig idCfg) || getRawConfig(config.getName()) != config) return;
      int id = idCfg.getConfigId();
      if (id != 0 && _configsById.get(id) == config) return;

      _configsById.values().remove(config);
      if (id != 0) {
        var other = _configsById.put(id, config);
        if (other != null) {
          log.warning("Config id collision", "group", _name, "id", id,
            "config", config.getName(), "other", other.getName());
        }
      }
    }

    /** Configurations mapped by id, if applicable. */
    protected final Map<Integer, ManagedConfig> _configsById = new HashMap<>();
  }

  /**
   * Returns the group name for the specified config class.
   */
  public static String getName (Class<?> clazz)
  {
    String cstr = clazz.getName();
    cstr = cstr.substring(Math.max(cstr.lastIndexOf('.'), cstr.lastIndexOf('$')) + 1);
    cstr = cstr.endsWith("Config") ? cstr.substring(0, cstr.length() - 6) : cstr;
    return StringUtil.toUSLowerCase(StringUtil.unStudlyName(cstr));
  }

  /**
   * Create a ConfigGroup for the specified config class.
   */
  public static <T extends ManagedConfig> ConfigGroup<T> create (Class<T> clazz)
  {
    return IdConfig.class.isAssignableFrom(clazz)
      ? new IdConfigGroup<T>(clazz)
      : new ConfigGroup<T>(clazz);
  }

  /**
   * Creates a new config group for the specified class.
   */
  protected ConfigGroup (Class<T> clazz)
  {
    initConfigClass(clazz);
  }

  /**
   * No-arg constructor for deserialization.
   */
  public ConfigGroup ()
  {
  }

  /**
   * Initializes this group.
   */
  public void init (ConfigManager cfgmgr)
  {
    init(cfgmgr, FunctionUtil.getNoopConsumer());
  }

  /**
   * Initializes this group.
   */
  public void init (ConfigManager cfgmgr, Consumer<Exception> exceptionConsumer)
  {
    _cfgmgr = cfgmgr;

    // init configs deserialized or copied in before we had a manager
    // (before reading, since insertConfig() inits whatever it reads)
    for (ManagedConfig config : getRawConfigs()) {
      config.init(cfgmgr);
    }

    // load the existing configurations (first checking for an xml file, then a binary file)
    if (_cfgmgr.getConfigPath() != null) {
      boolean readXml = readConfigs(true, exceptionConsumer);
      if (readXml || readConfigs(false, exceptionConsumer)) {
        log.debug("Read configurations for group " + _name + ".");
      }
      noteFileChecksum(readXml);
    }
  }

  /**
   * Returns the name of this group.
   */
  public String getName ()
  {
    return _name;
  }

  /**
   * Returns the class of the configurations in this group.
   */
  public Class<T> getConfigClass ()
  {
    return _cclass;
  }

  /**
   * Are this group's configs {@link IdConfig}s, which may be looked up by id?
   */
  public boolean hasIds ()
  {
    return false;
    //return IdConfig.class.isAssignableFrom(_cclass);
  }

  /**
   * Get the classes of possible raw config types that we can use in this group: those declared
   * by the config class's {@link EditorTypes} plus any registered for it in the editor type
   * config. The first is the default for new configs.
   */
  public List<Class<?>> getRawConfigClasses ()
  {
    return ImmutableList.copyOf(Property.getSubtypesOf(_cclass));
  }

  /**
   * Retrieves a configuration by name.
   */
  public T getConfig (String name)
  {
    return actualize(getRawConfig(name));
  }

  /**
   * Retrieves a configuration by id.
   */
  public T getConfig (int id)
  {
    return actualize(getRawConfig(id));
  }

  /**
   * Get the <em>raw</em> configuration by name.
   * This method is for editing and other "configging the configs" uses and may
   * return a DerivedConfig instance.
   */
  public ManagedConfig getRawConfig (String name)
  {
    return _configsByName.get(name);
  }

  /**
   * Get the <em>raw</em> configuration by id.
   * This method is for editing and other "configging the configs" uses and may
   * return a DerivedConfig instance.
   */
  public ManagedConfig getRawConfig (int id)
  {
    log.warning("Attempted config lookup by id for non-id group.", "group", _cclass, "id", id);
    return null;
  }

  /**
   * Returns the collection of all registered configurations.
   */
  public Iterable<T> getConfigs ()
  {
    return Iterables.transform(getRawConfigs(), this::actualize);
  }

  /**
   * Return all the <em>raw</em> configurations.
   * This method is for editing and other "configging the configs" uses and may
   * return DerivedConfig instances.
   */
  public Iterable<ManagedConfig> getRawConfigs ()
  {
    return _configsByName.values();
  }

  /**
   * Returns a <em>view</em> of the names of all registered configurations.
   */
  public Set<String> getConfigNames ()
  {
    return Collections.unmodifiableSet(_configsByName.keySet());
  }

  /**
   * Adds a listener for configuration events.
   */
  public void addListener (ConfigGroupListener listener)
  {
    if (_listeners == null) {
      _listeners = ObserverList.newFastUnsafe();
    }
    _listeners.add(listener);
  }

  /**
   * Removes a configuration event listener.
   */
  public void removeListener (ConfigGroupListener listener)
  {
    if (_listeners != null) {
      _listeners.remove(listener);
      if (_listeners.isEmpty()) {
        _listeners = null;
      }
    }
  }

  /**
   * Adds all of the supplied configurations to the set.
   */
  public void addConfigs (Collection<? extends ManagedConfig> configs)
  {
    for (ManagedConfig config : configs) {
      addConfig(config);
    }
  }

  /**
   * Adds a configuration to the set.
   */
  public final void addConfig (ManagedConfig config)
  {
    addConfig(config, true);
  }

  /**
   * Adds a configuration to the set, avoiding the normal event firing.
   *
   * Don't use this unless you know what you're doing.
   */
  public final void addConfig (ManagedConfig config, boolean fireEvents)
  {
    if (!_cclass.isInstance(config) && !(config instanceof DerivedConfig)) {
      Class<?> clazz = (config == null) ? null : config.getClass();
      throw new IllegalArgumentException(clazz + " is not of type " + _cclass);
    }
    var oldCfg = insertConfig(config);
    if (fireEvents) {
      if (oldCfg != null) {
        // tell any listeners that the old one has changed. They should in turn end up
        // listening on the new one...
        oldCfg.wasUpdated();
        fireConfigRemoved(oldCfg);
      }
      fireConfigAdded(config);
    }
  }

  /**
   * Removes a configuration from the set.
   */
  public final void removeConfig (ManagedConfig config)
  {
    ManagedConfig oldCfg = deleteConfig(config);
    if (oldCfg != null) {
      // notify listeners that the config has "changed" and then remove it
      oldCfg.wasUpdated();
      fireConfigRemoved(oldCfg);
    }
  }

  /**
   * Saves this group's configurations.
   */
  public final void save ()
  {
    save(getConfigFile(true));
    noteFileChecksum(true);
  }

  /**
   * Compares this group's file with when we last loaded or saved it. If it changed (say,
   * someone pulled while it was open in an editor) or can't be read, saving over it would
   * undo the change.
   */
  public FileState calculateFileState ()
  {
    File file = getConfigFile(true);
    if (!Objects.equals(file, _checksumFile)) {
      // the resource directory moved since we loaded (the in-game editor points it at a
      // checkout), so there's nothing to compare against until we save there
      return FileState.UNCHANGED;
    }
    long checksum = calculateChecksum(file);
    if (checksum == UNREADABLE_CHECKSUM || _fileChecksum == UNREADABLE_CHECKSUM) {
      return FileState.UNREADABLE;
    }
    return checksum == _fileChecksum ? FileState.UNCHANGED : FileState.CHANGED;
  }

  /**
   * Saves this group's configurations beside its file, as <name>.xml.mine (not .xml, which the
   * build would pick up).
   *
   * @return the file saved.
   */
  public File saveAsMine ()
  {
    File file = getConfigFile(true);
    File mine = new File(file.getParentFile(), file.getName() + ".mine");
    save(mine);
    return mine;
  }

  /**
   * Saves this group's configurations to the specified file.
   */
  public final void save (File file)
  {
    save(file, true);
  }

  /**
   * Saves this group's configurations to the specified file.
   */
  public final void save (File file, boolean xml)
  {
    save(getRawConfigs(), file, xml);
  }

  /**
   * Saves this group's configurations to the specified file.
   */
  public final void save (Iterable<? extends ManagedConfig> rawConfigs, File file)
  {
    save(rawConfigs, file, true);
  }

  /**
   * Save the specified configs to the specified file.
   */
  public void save (Iterable<? extends ManagedConfig> rawConfigs, File file, boolean xml)
  {
    ManagedConfig[] array = toSaveableArray(rawConfigs);
    if (array == null) {
      return; // nothing to do
    }

    Object toSave;
    if (array.getClass().componentType() == _cclass) toSave = array;
    else {
      var data = new Data();
      data.cclass = _cclass;
      data.array = array;
      toSave = data;
    }

    try {
      Closer closer = Closer.create();
      try {
        LazyOutputStream stream = closer.register(new LazyOutputStream(file));
        Exporter xport = closer.register(
            xml ? new XMLExporter(stream) : new BinaryExporter(stream));
        xport.setReplacer(_cfgmgr.getSaveReplacer(this));
        xport.writeObject(toSave);

      } finally {
        closer.close();
      }

    } catch (IOException e) {
      log.warning("Error writing configurations [file=" + file + "].", e);
    }
  }

  /**
   * Return the raw configs as they should be saved, which may be an empty array,
   * or null if the entire group is stripped.
   */
  public ManagedConfig[] toSaveableArray ()
  {
    return toSaveableArray(getRawConfigs());
  }

  /**
   * Return the raw configs as they should be saved, which may be an empty array,
   * or null if the entire group is stripped.
   */
  protected ManagedConfig[] toSaveableArray (Iterable<? extends ManagedConfig> rawConfigs)
  {
    Class<? extends ManagedConfig> clazz =
        Iterables.any(rawConfigs, Predicates.instanceOf(DerivedConfig.class))
      ? ManagedConfig.class
      : _cclass;
    return _cfgmgr.toSaveableArray(_cclass, rawConfigs, clazz);
  }

  /**
   * Reverts to the last saved configurations.
   */
  public void revert ()
  {
    noteFileChecksum(load(getConfigFile(true)));
  }

  /**
   * Loads the configurations from the specified file.
   *
   * @return whether it could be read.
   */
  public final boolean load (File file)
  {
    return load(file, false);
  }

  /**
   * Loads the configurations from the specified file.
   *
   * @param merge if true, merge with the existing configurations; do not delete configurations
   * that do not exist in the file.
   * @return whether it could be read.
   */
  public boolean load (File file, boolean merge)
  {
    // read in the array of configurations
    ManagedConfig[] array;
    try {
      Importer in = new XMLImporter(new FileInputStream(file));
      array = readData(in.readObject());
      in.close();

    } catch (IOException e) {
      log.warning("Error reading configurations [file=" + file + "].", e);
      return false;
    }
    validateOuters(array);
    load(Arrays.asList(array), merge, false);
    return true;
  }

  /**
   * Writes the fields of this object.
   */
  public void writeFields (Exporter out)
    throws IOException
  {
    ManagedConfig[] array;
    if (_cfgmgr != null) {
      array = _cfgmgr.toSaveableArray(_cclass, getRawConfigs(), ManagedConfig.class);

    } else {
      // This code path seems to be necessary for saving sub-groups in a UI for PX, when
      // doing something like dat2xml...
      // I'm not sure why, it's very possible that it just never needed the cfgmgr
      // before and that particular thing never got tested when I made _cfgmgr
      // responsible for saving the array?
      array = Iterables.toArray(getRawConfigs(), ManagedConfig.class);
    }

    // write the sorted configs out as a raw object
    out.write("configs", array, null, Object.class);
    out.write("class", String.valueOf(_cclass.getName()));
  }

  /**
   * Reads the fields of this object.
   */
  public void readFields (Importer in)
    throws IOException
  {
    // read in the configs and determine the type
    ManagedConfig[] configs = (ManagedConfig[])in.read("configs", null, Object.class);
    String classname = in.read("class", (String)null);
    Class<?> clazz;
    if (classname != null) {
      try {
        clazz = Class.forName(classname);
      } catch (Exception e) {
        throw (IOException)new IOException("Unknown class: " + classname).initCause(e);
      }
    } else {
      // oldstyle- determine class from array element type
      clazz = configs.getClass().getComponentType();
    }

    @SuppressWarnings("unchecked")
    Class<T> tclazz = (Class<T>)clazz;
    initConfigClass(tclazz);

    // populate the maps
    initConfigs(configs);
  }

  // documentation inherited from interface Copyable
  public Object copy (Object dest)
  {
    return copy(dest, null);
  }

  // documentation inherited from interface Copyable
  public Object copy (Object dest, Object outer)
  {
    ConfigGroup<T> other;
    if (dest != null && dest.getClass() == getClass()) {
      @SuppressWarnings("unchecked") ConfigGroup<T> that = (ConfigGroup<T>)dest;
      other = that;
    } else other = create(_cclass);
    other.load(getRawConfigs(), false, true);
    return other;
  }

  /**
   * Initializes the configuration class immediately after construction or deserialization.
   */
  protected void initConfigClass (Class<T> clazz)
  {
    _cclass = clazz;
    _name = getName(clazz);
  }

  protected ManagedConfig[] readData (Object imported)
    throws IOException
  {
    if (imported instanceof Data data) {
      if (data.cclass != _cclass) {
        throw new IOException("Mismatch! Expected " + _cclass + ", got " + data.cclass + ".");
      }
      return data.array;
    }
    return (ManagedConfig[])imported;
  }

  /**
   * Attempts to read the initial set of configurations.
   *
   * @return true if successful, false otherwise.
   */
  protected boolean readConfigs (boolean xml, Consumer<Exception> exceptionConsumer)
  {
    InputStream stream = getConfigStream(xml);
    if (stream == null) {
      return false;
    }
    ManagedConfig[] configs;
    try {
      Importer in = xml ? new XMLImporter(stream) : new BinaryImporter(stream);
      configs = readData(in.readObject());
      in.close();

    } catch (Exception e) { // IOException, ClassCastException
      exceptionConsumer.accept(e);
      log.warning("Error reading configurations.", "group", _name, e);
      return false;
    }

    if (xml) {
      validateOuters(configs);
    }
    initConfigs(configs);
    return true;
  }

  /**
   * Returns the configuration stream, or <code>null</code> if it doesn't exist.
   */
  protected InputStream getConfigStream (boolean xml)
  {
    try {
      return _cfgmgr.getResourceManager().getResource(getConfigPath(xml));
    } catch (IOException e) {
      return null;
    }
  }

  /**
   * Returns the configuration file.
   */
  protected File getConfigFile (boolean xml)
  {
    return _cfgmgr.getResourceManager().getResourceFile(getConfigPath(xml));
  }

  /**
   * Notes our xml file and its checksum, to tell later whether it changed on disk.
   *
   * @param read whether we just read or wrote the file: if it exists and we couldn't read it
   * (say, git conflict markers), it must never be saved over.
   */
  protected void noteFileChecksum (boolean read)
  {
    _checksumFile = getConfigFile(true);
    _fileChecksum = calculateChecksum(_checksumFile);
    if (!read && _fileChecksum != NO_FILE_CHECKSUM) {
      _fileChecksum = UNREADABLE_CHECKSUM;
    }
  }

  /**
   * Returns a checksum of the file, NO_FILE_CHECKSUM if there's none (configs from a bundle or
   * a .dat file, or no resource directory), or UNREADABLE_CHECKSUM.
   */
  protected static long calculateChecksum (@Nullable File file)
  {
    if (file == null || !file.exists()) {
      return NO_FILE_CHECKSUM;
    }
    try (var in = new CheckedInputStream(new FileInputStream(file), new CRC32C())) {
      in.transferTo(OutputStream.nullOutputStream());
      return in.getChecksum().getValue();
    } catch (IOException e) {
      log.warning("Error reading configurations for checksum [file=" + file + "].", e);
      return UNREADABLE_CHECKSUM;
    }
  }

  /**
   * Returns the path of the config resource associated with this group.
   */
  protected String getConfigPath (boolean xml)
  {
    return _cfgmgr.getConfigPath() + _name + (xml ? ".xml" : ".dat");
  }

  /**
   * Validates the outer object references of the supplied configs.
   */
  protected void validateOuters (ManagedConfig[] configs)
  {
    for (ManagedConfig config : configs) {
      if (!(config instanceof DerivedConfig)) {
        config.validateOuters(_name + ":" + config.getName());
      }
    }
  }

  /**
   * Sets the initial set of configs.
   */
  protected void initConfigs (ManagedConfig[] configs)
  {
    for (ManagedConfig config : configs) {
      insertConfig(config);
    }
  }

  /**
   * Inserts the specified config, initializing it if we have a manager, and returns the config
   * it replaced, if any.
   */
  protected ManagedConfig insertConfig (ManagedConfig config)
  {
    if (config instanceof DerivedConfig deri) deri.cclass = _cclass;
    // a group being deserialized or copied has no manager yet; init(ConfigManager) does it later
    if (_cfgmgr != null) config.init(_cfgmgr);

    return _configsByName.put(config.getName(), config);
  }

  /**
   * Called by our manager when one of its configs has been updated, which may be one of ours.
   */
  protected void configUpdated (ManagedConfig config)
  {
    // nothing by default
  }

  /**
   * Deletes the specified config, return what was actually removed.
   */
  protected ManagedConfig deleteConfig (ManagedConfig config)
  {
    return _configsByName.remove(config.getName());
  }

  /**
   * Loads the specified configurations.
   *
   * @param merge if true, merge with the existing configurations; do not delete configurations
   * that do not exist in the collection.
   * @param clone if true, we must clone configurations that do not yet exist in the group.
   */
  protected void load (Iterable<ManagedConfig> nconfigs, boolean merge, boolean clone)
  {
    // add any configurations that don't already exist and update those that do
    HashSet<String> names = new HashSet<String>();
    for (ManagedConfig nconfig : nconfigs) {
      String name = nconfig.getName();
      names.add(name);

      ManagedConfig oconfig = getRawConfig(name);
      if (oconfig == null) {
        addConfig(clone ? (ManagedConfig)nconfig.clone() : nconfig);

      } else if (!nconfig.equals(oconfig)) {
        if (nconfig instanceof DerivedConfig dconfig) {
          dconfig.cclass = _cclass;
        }
        ManagedConfig copied = (ManagedConfig)nconfig.copy(oconfig);
        if (copied == oconfig) {
          oconfig.wasUpdated();
        } else {
          removeConfig(oconfig);
          addConfig(copied);
        }
      }
    }

    if (merge) {
      return;
    }

    // remove any configurations not present in the array (if not merging)
    for (ManagedConfig cfg : Lists.newArrayList(getRawConfigs())) {
      if (!names.contains(cfg.getName())) {
        removeConfig(cfg);
      }
    }
  }

  /**
   * Utility to cast/promote a config value to our class type.
   */
  protected T actualize (ManagedConfig val)
  {
    if (val instanceof DerivedConfig) {
      val = val.getInstance((ArgumentMap)null);
    }
    return _cclass.cast(val);
  }

  /**
   * Fires a configuration added event.
   */
  protected void fireConfigAdded (ManagedConfig config)
  {
    if (_listeners == null) {
      return;
    }
    final ConfigEvent<ManagedConfig> event = new ConfigEvent<ManagedConfig>(this, config);
    _listeners.apply(listener -> {
      listener.configAdded(event);
      return true;
    });
  }

  /**
   * Fires a configuration removed event.
   */
  protected void fireConfigRemoved (ManagedConfig config)
  {
    if (_listeners == null) {
      return;
    }
    final ConfigEvent<ManagedConfig> event = new ConfigEvent<ManagedConfig>(this, config);
    _listeners.apply(listener -> {
      listener.configRemoved(event);
      return true;
    });
  }

  /** The configuration manager that created this group. */
  protected ConfigManager _cfgmgr;

  /** The name of this group. */
  protected String _name;

  /** The configuration class. */
  protected Class<T> _cclass;

  /** Configurations mapped by name. */
  protected HashMap<String, ManagedConfig> _configsByName = new HashMap<String, ManagedConfig>();

  /** Configuration event listeners. */
  protected ObserverList<ConfigGroupListener> _listeners;

  /** How a group's file compares with when we last loaded or saved it. */
  public enum FileState { UNCHANGED, CHANGED, UNREADABLE }

  /** Our xml file when we last loaded or saved it. */
  protected File _checksumFile;

  /** That file's checksum then (see calculateChecksum). */
  protected long _fileChecksum = NO_FILE_CHECKSUM;

  /** Checksums for a missing or unreadable file: a CRC32C is never negative. */
  protected static final long NO_FILE_CHECKSUM = -1L, UNREADABLE_CHECKSUM = -2L;
}
