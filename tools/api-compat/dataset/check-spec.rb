#!/usr/bin/env ruby
# encoding: utf-8
#
# Schema and consistency check for the test dataset (DOCKER-002).
#
#   ruby tools/api-compat/dataset/check-spec.rb [spec.yaml [expected.yaml]]
#
# Standard library only (System Ruby 2.6 works). Exit status 0 when everything
# holds, 1 with one "ERROR:" line per problem otherwise, 2 when a file cannot be read.
#
# What it checks
#   spec.yaml     dataset version; required fields of every track; unique ids; references
#                 (artists, albums, artwork, lyrics, playlists); agreement of every album's
#                 tracks on the album-level fields (album artists, compilation flag,
#                 directory, disc list); the generated folder of 600 tracks; playlists;
#                 and that every case of the test plan's dataset table is present
#                 (REQUIRED_CASES below, with the plan's wording).
#   expected.yaml dataset version; the counts agree with what spec.yaml contains (albums,
#                 artists, tracks, playlists, per-format and per-album numbers); per-server
#                 differences name an existing spec id, a known status and a citation of the
#                 evidence file (with a line or a section), or say what will settle them, or
#                 (status 'observed') name the live run that measured them.
#
# Statuses of an expected.yaml entry (per_server entries and count_adjustments components)
#   documented       an evidence note states it: 'evidence' cites that note (file plus line or section)
#   none-documented  the note describes the area and lists no difference: same citation rule
#   unknown          nothing settles it yet: 'settled_by' says what will; a count delta is 'unknown'
#   observed         measured in a live run: 'observed_in' (non-empty string) names the run (task,
#                    date, server version, image digest prefix, method); a count delta must be
#                    numeric; 'evidence' is optional and, when present, follows the citation rule

require 'yaml'
require 'set'

Encoding.default_external = Encoding::UTF_8
Encoding.default_internal = Encoding::UTF_8

HERE = File.expand_path(File.dirname(__FILE__))
SPEC_PATH = ARGV[0] || File.join(HERE, 'spec.yaml')
EXPECTED_PATH = ARGV[1] || File.join(HERE, 'expected.yaml')

SPEC_SECTIONS = %w[dataset generation formats artwork lyrics artists albums tracks
                   generated_folders playlists cases].freeze
TRACK_REQUIRED = %w[id path album title artists album_artists compilation disc track year
                    genres format duration_s].freeze
ALBUM_REQUIRED = %w[id title album_artists compilation folder folder_cover].freeze
GENERATED_REQUIRED = %w[id album count track_from folder id_pattern path_pattern title_pattern
                        artists album_artists compilation disc year genres format duration_s
                        tone_hz_base].freeze
PLAYLIST_REQUIRED = %w[id name owner public delivery entries].freeze
DELIVERIES = %w[api file nsp].freeze
LYRIC_SOURCES = %w[embedded lrc txt].freeze
ID_PREFIX = { artist: 'ar-', album: 'al-', track: 't-', generated_folder: 'gf-',
              playlist: 'pl-', artwork: 'art-', lyrics: 'ly-' }.freeze

# The five servers of the plan (Airsonic Advanced is no longer a target) and the
# evidence note each one's citations must come from.
SERVERS = {
  'lms' => 'docs/api/evidence/server-lms.md',
  'navidrome' => 'docs/api/evidence/server-navidrome.md',
  'gonic' => 'docs/api/evidence/server-gonic.md',
  'ampache' => 'docs/api/evidence/server-ampache.md',
  'nextcloud-music' => 'docs/api/evidence/server-nextcloud-music.md'
}.freeze
STATUSES = %w[documented none-documented unknown observed].freeze

$errors = []

def err(msg)
  $errors << msg
end

def load_yaml(path)
  text = File.read(path, encoding: 'UTF-8')
  YAML.safe_load(text, [], [], false, path)
rescue Errno::ENOENT
  warn "ERROR: cannot read #{path}: no such file"
  exit 2
rescue Psych::SyntaxError, StandardError => e
  warn "ERROR: #{path} is not valid YAML: #{e.message}"
  exit 2
end

def blank?(v)
  v.nil? || (v.respond_to?(:empty?) && v.empty?)
end

def a_hash?(v)
  v.is_a?(Hash)
end

def a_list?(v)
  v.is_a?(Array)
end

def nonempty_string?(v)
  v.is_a?(String) && !v.strip.empty?
end

def expand_pattern(pattern, n)
  pattern.gsub('{track:03d}', format('%03d', n))
end

spec = load_yaml(SPEC_PATH)
unless a_hash?(spec)
  warn "ERROR: #{SPEC_PATH}: top level must be a mapping"
  exit 2
end

# ---------------------------------------------------------------------------
# 1. Structure and version
# ---------------------------------------------------------------------------
SPEC_SECTIONS.each { |s| err("spec: missing top-level section '#{s}'") unless spec.key?(s) }

dataset = spec['dataset']
spec_version = a_hash?(dataset) ? dataset['version'] : nil
if spec_version.nil?
  err("spec: dataset.version is missing")
elsif !spec_version.is_a?(Integer) || spec_version < 1
  err("spec: dataset.version must be a positive integer, got #{spec_version.inspect}")
end

formats   = a_hash?(spec['formats']) ? spec['formats'] : {}
artwork   = a_list?(spec['artwork']) ? spec['artwork'] : []
lyrics    = a_list?(spec['lyrics']) ? spec['lyrics'] : []
artists   = a_list?(spec['artists']) ? spec['artists'] : []
albums    = a_list?(spec['albums']) ? spec['albums'] : []
tracks    = a_list?(spec['tracks']) ? spec['tracks'] : []
gfolders  = a_list?(spec['generated_folders']) ? spec['generated_folders'] : []
playlists = a_list?(spec['playlists']) ? spec['playlists'] : []
cases_map = a_hash?(spec['cases']) ? spec['cases'] : {}

%w[artwork lyrics artists albums tracks generated_folders playlists].each do |s|
  err("spec: '#{s}' must be a list") if spec.key?(s) && !a_list?(spec[s])
end
err("spec: 'formats' must be a mapping") if spec.key?('formats') && !a_hash?(spec['formats'])
err("spec: 'cases' must be a mapping") if spec.key?('cases') && !a_hash?(spec['cases'])

# ---------------------------------------------------------------------------
# 2. Ids: unique across the whole file, with the prefix of their kind
# ---------------------------------------------------------------------------
registry = {} # id => kind

register = lambda do |entry, kind, where|
  unless a_hash?(entry)
    err("#{where}: entry must be a mapping, got #{entry.inspect}")
    next nil
  end
  id = entry['id']
  unless nonempty_string?(id)
    err("#{where}: missing id")
    next nil
  end
  err("#{where}: id '#{id}' should start with '#{ID_PREFIX[kind]}'") unless id.start_with?(ID_PREFIX[kind])
  if registry.key?(id)
    err("#{where}: duplicate id '#{id}' (already used by a #{registry[id]})")
  else
    registry[id] = kind
  end
  id
end

artists.each_with_index   { |e, i| register.call(e, :artist, "artists[#{i}]") }
albums.each_with_index    { |e, i| register.call(e, :album, "albums[#{i}]") }
artwork.each_with_index   { |e, i| register.call(e, :artwork, "artwork[#{i}]") }
lyrics.each_with_index    { |e, i| register.call(e, :lyrics, "lyrics[#{i}]") }
gfolders.each_with_index  { |e, i| register.call(e, :generated_folder, "generated_folders[#{i}]") }
playlists.each_with_index { |e, i| register.call(e, :playlist, "playlists[#{i}]") }
tracks.each_with_index    { |e, i| register.call(e, :track, "tracks[#{i}]") }

artist_by_id  = artists.select { |e| a_hash?(e) }.map { |e| [e['id'], e] }.to_h
album_by_id   = albums.select { |e| a_hash?(e) }.map { |e| [e['id'], e] }.to_h
art_by_id     = artwork.select { |e| a_hash?(e) }.map { |e| [e['id'], e] }.to_h
lyrics_by_id  = lyrics.select { |e| a_hash?(e) }.map { |e| [e['id'], e] }.to_h
gf_by_id      = gfolders.select { |e| a_hash?(e) }.map { |e| [e['id'], e] }.to_h

# ---------------------------------------------------------------------------
# 3. Formats, artwork, lyrics, artists
# ---------------------------------------------------------------------------
formats.each do |key, f|
  where = "formats.#{key}"
  unless a_hash?(f)
    err("#{where}: must be a mapping")
    next
  end
  %w[extension container codec phone_playable].each { |k| err("#{where}: missing '#{k}'") unless f.key?(k) }
  err("#{where}.phone_playable must be true or false") unless [true, false].include?(f['phone_playable'])
end

artwork.each_with_index do |a, i|
  next unless a_hash?(a)
  where = "artwork #{a['id'] || i}"
  err("#{where}: kind must be 'embedded' or 'folder'") unless %w[embedded folder].include?(a['kind'])
  err("#{where}: folder artwork needs a 'file' name") if a['kind'] == 'folder' && !nonempty_string?(a['file'])
  err("#{where}: missing image_format") unless nonempty_string?(a['image_format'])
  err("#{where}: size_px must be a positive integer") unless a['size_px'].is_a?(Integer) && a['size_px'] > 0
end

lyrics.each_with_index do |l, i|
  next unless a_hash?(l)
  where = "lyrics #{l['id'] || i}"
  err("#{where}: needs 'plain' lines, 'timed' lines or both") if blank?(l['plain']) && blank?(l['timed'])
  if l.key?('plain') && !(a_list?(l['plain']) && l['plain'].all? { |s| nonempty_string?(s) })
    err("#{where}: 'plain' must be a list of non-empty strings")
  end
  if l.key?('timed')
    if a_list?(l['timed']) && l['timed'].all? { |t| a_hash?(t) && t['at_s'].is_a?(Numeric) && nonempty_string?(t['text']) }
      times = l['timed'].map { |t| t['at_s'] }
      err("#{where}: 'timed' lines must be in increasing time order") unless times == times.sort
    else
      err("#{where}: 'timed' must be a list of {at_s: number, text: string}")
    end
  end
end

used_artists = Set.new
artists.each_with_index do |a, i|
  next unless a_hash?(a)
  err("artist #{a['id'] || i}: missing name") unless nonempty_string?(a['name'])
end

# ---------------------------------------------------------------------------
# 4. Albums
# ---------------------------------------------------------------------------
albums.each_with_index do |al, i|
  next unless a_hash?(al)
  where = "album #{al['id'] || i}"
  ALBUM_REQUIRED.each { |k| err("#{where}: missing '#{k}'") unless al.key?(k) }
  err("#{where}: title must be a non-empty string") unless nonempty_string?(al['title'])
  err("#{where}: compilation must be true or false") unless [true, false].include?(al['compilation'])
  err("#{where}: folder must be a non-empty string ('.' is the library root)") unless nonempty_string?(al['folder'])
  if a_list?(al['album_artists'])
    al['album_artists'].each do |ref|
      if artist_by_id.key?(ref) then used_artists << ref else err("#{where}: album_artists refers to unknown artist '#{ref}'") end
    end
  else
    err("#{where}: album_artists must be a list ([] = no album-artist tag)")
  end
  fc = al['folder_cover']
  unless fc.nil?
    if !art_by_id.key?(fc)
      err("#{where}: folder_cover refers to unknown artwork '#{fc}'")
    elsif art_by_id[fc]['kind'] != 'folder'
      err("#{where}: folder_cover '#{fc}' is not folder artwork")
    end
  end
  next unless al.key?('discs') && !al['discs'].nil?
  if a_list?(al['discs']) && !al['discs'].empty?
    nums = al['discs'].map { |d| a_hash?(d) ? d['number'] : nil }
    err("#{where}: disc numbers must be unique integers") unless nums.all? { |n| n.is_a?(Integer) } && nums.uniq.size == nums.size
    al['discs'].each { |d| err("#{where}: every disc needs a 'subtitle' or the list is not a titled multi-disc list") if a_hash?(d) && d.key?('subtitle') && !nonempty_string?(d['subtitle']) }
  else
    err("#{where}: discs must be a non-empty list when present")
  end
end

# ---------------------------------------------------------------------------
# 5. Tracks: hand-specified ones, then the expansion of the generated folders
# ---------------------------------------------------------------------------
all_tracks = [] # every track entry, curated and generated, as plain hashes
curated_count = 0

check_track = lambda do |t, where, generated|
  TRACK_REQUIRED.each { |k| err("#{where}: missing required field '#{k}'") unless t.key?(k) }
  err("#{where}: path must be a relative, non-empty string without '..'") unless nonempty_string?(t['path']) && !t['path'].start_with?('/') && !t['path'].split('/').include?('..')
  err("#{where}: title must be null or a non-empty string") unless t['title'].nil? || nonempty_string?(t['title'])
  %w[artists album_artists genres].each do |k|
    if a_list?(t[k]) && t[k].all? { |s| nonempty_string?(s) } then nil else err("#{where}: #{k} must be a list of ids/strings") end
  end
  if a_list?(t['artists'])
    t['artists'].each do |ref|
      if artist_by_id.key?(ref) then used_artists << ref else err("#{where}: artists refers to unknown artist '#{ref}'") end
    end
  end
  if a_list?(t['album_artists'])
    t['album_artists'].each do |ref|
      if artist_by_id.key?(ref) then used_artists << ref else err("#{where}: album_artists refers to unknown artist '#{ref}'") end
    end
  end
  err("#{where}: genres must not repeat a value") if a_list?(t['genres']) && t['genres'].uniq.size != t['genres'].size
  err("#{where}: compilation must be true or false") unless [true, false].include?(t['compilation'])
  err("#{where}: disc must be null or a positive integer") unless t['disc'].nil? || (t['disc'].is_a?(Integer) && t['disc'] > 0)
  err("#{where}: track must be null or a positive integer") unless t['track'].nil? || (t['track'].is_a?(Integer) && t['track'] > 0)
  err("#{where}: year must be null or an integer between 1900 and 2100") unless t['year'].nil? || (t['year'].is_a?(Integer) && t['year'] >= 1900 && t['year'] <= 2100)
  err("#{where}: duration_s must be a positive number") unless t['duration_s'].is_a?(Numeric) && t['duration_s'] > 0

  fmt = formats[t['format']]
  if fmt.nil?
    err("#{where}: format '#{t['format']}' is not defined in formats")
  elsif nonempty_string?(t['path']) && File.extname(t['path']).sub('.', '') != fmt['extension']
    err("#{where}: path extension does not match format '#{t['format']}' (.#{fmt['extension']})")
  end

  if t.key?('embedded_cover') && !t['embedded_cover'].nil?
    ref = t['embedded_cover']
    if !art_by_id.key?(ref) then err("#{where}: embedded_cover refers to unknown artwork '#{ref}'")
    elsif art_by_id[ref]['kind'] != 'embedded' then err("#{where}: embedded_cover '#{ref}' is not embedded artwork") end
  end

  if t.key?('lyrics') && !t['lyrics'].nil?
    ly = t['lyrics']
    if a_hash?(ly) && lyrics_by_id.key?(ly['ref']) && a_list?(ly['sources']) && !ly['sources'].empty? &&
       ly['sources'].all? { |s| LYRIC_SOURCES.include?(s) }
      entry = lyrics_by_id[ly['ref']]
      ly['sources'].each do |s|
        err("#{where}: lyrics source '#{s}' needs 'timed' lines in #{ly['ref']}") if s == 'lrc' && blank?(entry['timed'])
        err("#{where}: lyrics source '#{s}' needs 'plain' lines in #{ly['ref']}") if %w[embedded txt].include?(s) && blank?(entry['plain'])
      end
    else
      err("#{where}: lyrics must be {ref: <lyrics id>, sources: [#{LYRIC_SOURCES.join(', ')}]}")
    end
  end

  if t.key?('replay_gain') && !t['replay_gain'].nil?
    rg = t['replay_gain']
    ok_keys = %w[track_gain_db track_peak album_gain_db album_peak]
    unless a_hash?(rg) && !rg.empty? && rg.keys.all? { |k| ok_keys.include?(k) } && rg.values.all? { |v| v.is_a?(Numeric) }
      err("#{where}: replay_gain must be a non-empty mapping of numbers using #{ok_keys.join(', ')}")
    end
  end
end

tracks.each_with_index do |t, i|
  next unless a_hash?(t)
  curated_count += 1
  check_track.call(t, "track #{t['id'] || i}", false)
  all_tracks << t
end

generated_ids = []
gfolders.each_with_index do |g, i|
  next unless a_hash?(g)
  where = "generated folder #{g['id'] || i}"
  GENERATED_REQUIRED.each { |k| err("#{where}: missing required field '#{k}'") unless g.key?(k) }
  unless g['count'].is_a?(Integer) && g['count'] > 0 && g['track_from'].is_a?(Integer)
    err("#{where}: count and track_from must be integers (count > 0)")
    next
  end
  %w[id_pattern path_pattern title_pattern].each do |k|
    err("#{where}: #{k} must contain '{track:03d}'") unless g[k].is_a?(String) && g[k].include?('{track:03d}')
  end
  next unless nonempty_string?(g['id_pattern']) && nonempty_string?(g['path_pattern']) && nonempty_string?(g['title_pattern'])
  (g['track_from']...(g['track_from'] + g['count'])).each do |n|
    t = {
      'id' => expand_pattern(g['id_pattern'], n),
      'path' => "#{g['folder']}/#{expand_pattern(g['path_pattern'], n)}",
      'album' => g['album'],
      'title' => expand_pattern(g['title_pattern'], n),
      'artists' => g['artists'], 'album_artists' => g['album_artists'],
      'compilation' => g['compilation'], 'disc' => g['disc'], 'track' => n,
      'year' => g['year'], 'genres' => g['genres'], 'format' => g['format'],
      'duration_s' => g['duration_s'], '_generated_by' => g['id']
    }
    generated_ids << t['id']
    if registry.key?(t['id'])
      err("#{where}: generated id '#{t['id']}' collides with a #{registry[t['id']]}")
    else
      registry[t['id']] = :track
    end
    # Only the first and the last expansion are reported in full, to keep messages short.
    check_track.call(t, "#{where} (track #{n})", true) if n == g['track_from'] || n == g['track_from'] + g['count'] - 1
    all_tracks << t
  end
end

# ---------------------------------------------------------------------------
# 6. Album agreement: every track of an album carries the album-level fields
# ---------------------------------------------------------------------------
tracks_by_album = Hash.new { |h, k| h[k] = [] }
all_tracks.each { |t| tracks_by_album[t['album']] << t }

all_tracks.each do |t|
  where = "track #{t['id']}"
  if t['album'].nil?
    err("#{where}: a track without an album must have no album artists and no compilation flag") if (a_list?(t['album_artists']) && !t['album_artists'].empty?) || t['compilation'] == true
    next
  end
  al = album_by_id[t['album']]
  if al.nil?
    err("#{where}: album '#{t['album']}' does not exist")
    next
  end
  err("#{where}: album_artists #{t['album_artists'].inspect} differ from album #{al['id']} #{al['album_artists'].inspect}") unless t['album_artists'] == al['album_artists']
  err("#{where}: compilation flag differs from album #{al['id']}") unless t['compilation'] == al['compilation']

  discs = al['discs']
  if a_list?(discs) && !discs.empty?
    disc = discs.find { |d| a_hash?(d) && d['number'] == t['disc'] }
    if disc.nil?
      err("#{where}: disc #{t['disc'].inspect} is not one of album #{al['id']}'s discs")
    else
      want = disc['folder'] ? (al['folder'] == '.' ? disc['folder'] : "#{al['folder']}/#{disc['folder']}") : al['folder']
      got = File.dirname(t['path'].to_s)
      err("#{where}: directory '#{got}' differs from the album's directory for disc #{disc['number']} ('#{want}')") unless got == want
    end
  else
    err("#{where}: disc must be null or 1 on an album without a discs list") unless t['disc'].nil? || t['disc'] == 1
    got = File.dirname(t['path'].to_s)
    err("#{where}: directory '#{got}' differs from album #{al['id']}'s folder '#{al['folder']}'") unless got == al['folder']
  end
end

albums.each do |al|
  next unless a_hash?(al)
  err("album #{al['id']}: has no tracks") if tracks_by_album[al['id']].empty?
end
gfolders.each do |g|
  next unless a_hash?(g)
  al = album_by_id[g['album']]
  if al.nil?
    err("generated folder #{g['id']}: album '#{g['album']}' does not exist")
  elsif al['folder'] != g['folder']
    err("generated folder #{g['id']}: folder '#{g['folder']}' differs from album #{al['id']}'s folder '#{al['folder']}'")
  end
end

# Unique paths (also case-insensitively: macOS and Windows hosts), unique track numbers per disc.
seen_paths = {}
all_tracks.each do |t|
  next unless nonempty_string?(t['path'])
  key = t['path'].downcase
  if seen_paths.key?(key)
    err("track #{t['id']}: path '#{t['path']}' is also used by #{seen_paths[key]} (compared case-insensitively)")
  else
    seen_paths[key] = t['id']
  end
end
tracks_by_album.each do |album_id, list|
  next if album_id.nil?
  numbered = list.reject { |t| t['track'].nil? }
  numbered.group_by { |t| [t['disc'], t['track']] }.each do |(disc, num), dup|
    err("album #{album_id}: track number #{num} on disc #{disc.inspect} is used by #{dup.map { |t| t['id'] }.join(', ')}") if dup.size > 1
  end
end

# Every artist and every artwork / lyrics entry is used
artists.each { |a| err("artist #{a['id']}: never used by any track or album") if a_hash?(a) && !used_artists.include?(a['id']) }
used_art = Set.new
albums.each { |a| used_art << a['folder_cover'] if a_hash?(a) && a['folder_cover'] }
all_tracks.each { |t| used_art << t['embedded_cover'] if t['embedded_cover'] }
artwork.each { |a| err("artwork #{a['id']}: never used") if a_hash?(a) && !used_art.include?(a['id']) }
used_ly = Set.new
all_tracks.each { |t| used_ly << t['lyrics']['ref'] if a_hash?(t['lyrics']) }
lyrics.each { |l| err("lyrics #{l['id']}: never used") if a_hash?(l) && !used_ly.include?(l['id']) }

# ---------------------------------------------------------------------------
# 7. Playlists
# ---------------------------------------------------------------------------
track_by_id = all_tracks.map { |t| [t['id'], t] }.to_h
playlist_entry_counts = {}
smart_matches = {}
seen_names = {}
seen_files = {}

evaluate_match = lambda do |m, t|
  v = t[m['field']]
  case m['op']
  when 'in_range' then !v.nil? && v >= m['value'][0] && v <= m['value'][1]
  when 'gt' then !v.nil? && v > m['value']
  when 'lt' then !v.nil? && v < m['value']
  when 'is' then v == m['value']
  end
end

playlists.each_with_index do |p, i|
  next unless a_hash?(p)
  where = "playlist #{p['id'] || i}"
  # A smart playlist has no entries: its content is the result of "match".
  (p['kind'] == 'smart' ? PLAYLIST_REQUIRED - ['entries'] : PLAYLIST_REQUIRED).each { |k| err("#{where}: missing required field '#{k}'") unless p.key?(k) }
  err("#{where}: name must be a non-empty string") unless nonempty_string?(p['name'])
  if nonempty_string?(p['name'])
    err("#{where}: name '#{p['name']}' is also the name of #{seen_names[p['name']]} (Ampache returns the existing list for a repeated name)") if seen_names.key?(p['name'])
    seen_names[p['name']] ||= p['id']
  end
  err("#{where}: owner must be a non-empty string") unless nonempty_string?(p['owner'])
  err("#{where}: public must be true or false") unless [true, false].include?(p['public'])
  if a_list?(p['delivery']) && !p['delivery'].empty? && p['delivery'].all? { |d| DELIVERIES.include?(d) }
    if (p['delivery'] & %w[file nsp]).any?
      if nonempty_string?(p['file'])
        err("#{where}: file '#{p['file']}' is also used by #{seen_files[p['file']]}") if seen_files.key?(p['file'])
        seen_files[p['file']] ||= p['id']
        want_ext = p['delivery'].include?('nsp') ? '.nsp' : '.m3u8'
        err("#{where}: file must end in #{want_ext}") unless p['file'].end_with?(want_ext)
      else
        err("#{where}: delivery #{p['delivery'].inspect} needs a 'file' path")
      end
    end
  else
    err("#{where}: delivery must be a non-empty list of #{DELIVERIES.join(', ')}")
  end

  if p['kind'] == 'smart'
    m = p['match']
    if a_hash?(m) && %w[in_range gt lt is].include?(m['op']) && %w[year].include?(m['field'])
      smart_matches[p['id']] = all_tracks.count { |t| evaluate_match.call(m, t) }
      playlist_entry_counts[p['id']] = smart_matches[p['id']]
    else
      err("#{where}: smart playlist needs match {field: year, op: in_range|gt|lt|is, value: ...}")
    end
    err("#{where}: a smart playlist is delivered as 'nsp' only") unless p['delivery'] == ['nsp']
    next
  end

  e = p['entries']
  if a_list?(e)
    e.each { |ref| err("#{where}: entry '#{ref}' is not a track id of this dataset") unless track_by_id.key?(ref) }
    playlist_entry_counts[p['id']] = e.size
  elsif a_hash?(e) && e.keys == ['generated_folder']
    g = gf_by_id[e['generated_folder']]
    if g then playlist_entry_counts[p['id']] = g['count'] else err("#{where}: generated_folder '#{e['generated_folder']}' does not exist") end
  else
    err("#{where}: entries must be a list of track ids or {generated_folder: <id>}")
  end
end

# ---------------------------------------------------------------------------
# 8. Required cases: the dataset table of the test plan, with its wording.
#    Sources: DOCKER_TEST_ENVIRONMENT_DESIGN.md section 10 table ("design"),
#    SERVER_COMPATIBILITY_TEST_PLAN.md section 3 ("plan"), the task scope ("task").
# ---------------------------------------------------------------------------
all_names = []
artists.each { |a| all_names << a['name'] if a_hash?(a) }
albums.each { |a| all_names << a['title'] if a_hash?(a) }
all_tracks.each { |t| all_names << t['title'] if t['title'] }
playlists.each { |p| all_names << p['name'] if a_hash?(p) }
all_tracks.each { |t| all_names.concat(Array(t['genres'])) }

any_track = ->(&blk) { all_tracks.any?(&blk) }
curated = all_tracks.reject { |t| t['_generated_by'] }
years = all_tracks.map { |t| t['year'] }.compact

format_used = lambda do |key|
  all_tracks.any? { |t| t['format'] == key }
end

REQUIRED_CASES = [
  { key: 'tracks-about-60', source: 'design',
    wording: 'About 60 tracks across 8 artists and 12 albums (hand-specified tracks only; the 600-track folder is a separate case)',
    check: -> { curated.size >= 55 && curated.size <= 75 } },
  { key: 'two-genres-on-one-track', source: 'design',
    wording: 'two genres per some tracks',
    check: -> { any_track.call { |t| t['genres'].size >= 2 } } },
  { key: 'years-1965-to-2025', source: 'design',
    wording: 'years from 1965 to 2025',
    check: -> { years.min == 1965 && years.max == 2025 } },
  { key: 'track-without-year', source: 'design',
    wording: 'one track without year',
    check: -> { any_track.call { |t| t['year'].nil? } } },
  { key: 'multi-disc-albums-with-disc-subtitles', source: 'design',
    wording: 'Two multi-disc albums with disc subtitles',
    check: lambda {
      albums.count do |al|
        al['discs'].is_a?(Array) && al['discs'].size >= 2 && al['discs'].all? { |d| nonempty_string?(d['subtitle']) } &&
          tracks_by_album[al['id']].map { |t| t['disc'] }.uniq.size >= 2
      end >= 2
    } },
  { key: 'compilation-with-album-artist', source: 'design',
    wording: 'A compilation with an album-artist tag "Various Artists"',
    check: lambda {
      albums.any? { |al| al['compilation'] == true && al['album_artists'].map { |r| artist_by_id[r] && artist_by_id[r]['name'] } == ['Various Artists'] }
    } },
  { key: 'compilation-without-album-artist', source: 'design',
    wording: 'and one without (a compilation with no album-artist tag; here two: flagged and unflagged, several track artists)',
    check: lambda {
      albums.any? { |al| al['compilation'] == true && al['album_artists'].empty? && tracks_by_album[al['id']].flat_map { |t| t['artists'] }.uniq.size > 1 } &&
        albums.any? { |al| al['compilation'] == false && al['album_artists'].empty? && tracks_by_album[al['id']].flat_map { |t| t['artists'] }.uniq.size > 1 }
    } },
  { key: 'album-by-two-artists', source: 'design',
    wording: 'An album by two artists',
    check: -> { albums.any? { |al| al['album_artists'].size == 2 } } },
  { key: 'missing-title', source: 'design',
    wording: 'Missing title ... tags',
    check: -> { any_track.call { |t| t['title'].nil? } } },
  { key: 'missing-artist', source: 'design',
    wording: 'missing artist ... tags (no artist and no album-artist tag)',
    check: -> { any_track.call { |t| t['artists'].empty? && t['album_artists'].empty? } } },
  { key: 'missing-album', source: 'design',
    wording: 'missing album tags on three tracks',
    check: -> { any_track.call { |t| t['album'].nil? } } },
  { key: 'missing-genre', source: 'task',
    wording: 'missing year, genre or title',
    check: -> { any_track.call { |t| t['genres'].empty? } } },
  { key: 'names-ampersand-plus-hash-percent', source: 'design',
    wording: 'Names with & + # %',
    check: -> { %w[& + # %].all? { |c| all_names.any? { |n| n.include?(c) } } } },
  { key: 'names-quotes', source: 'design',
    wording: 'quotes (double quote and apostrophe)',
    check: -> { all_names.any? { |n| n.include?('"') } && all_names.any? { |n| n.include?("'") } } },
  { key: 'names-accents', source: 'design',
    wording: 'accents',
    check: -> { all_names.any? { |n| n =~ /[À-ɏ]/ } } },
  { key: 'names-cyrillic', source: 'design',
    wording: 'Cyrillic',
    check: -> { all_names.any? { |n| n =~ /\p{Cyrillic}/ } } },
  { key: 'names-japanese', source: 'design',
    wording: 'Japanese',
    check: -> { all_names.any? { |n| n =~ /[\p{Han}\p{Hiragana}\p{Katakana}]/ } } },
  { key: 'format-flac', source: 'design', wording: 'Formats: FLAC', check: -> { format_used.call('flac') } },
  { key: 'format-mp3', source: 'design', wording: 'MP3', check: -> { format_used.call('mp3') } },
  { key: 'format-ogg-vorbis', source: 'design', wording: 'Ogg Vorbis',
    check: -> { format_used.call('ogg') && formats['ogg'] && formats['ogg']['codec'] == 'vorbis' } },
  { key: 'format-opus', source: 'design', wording: 'Opus',
    check: -> { format_used.call('opus') && formats['opus'] && formats['opus']['codec'] == 'opus' } },
  { key: 'format-m4a-aac', source: 'design', wording: 'M4A (AAC)',
    check: -> { format_used.call('m4a') && formats['m4a'] && formats['m4a']['codec'] == 'aac' } },
  { key: 'format-wav', source: 'design', wording: 'WAV', check: -> { format_used.call('wav') } },
  { key: 'format-unplayable-container', source: 'design',
    wording: 'and one WMA the phone cannot decode (a container the phone cannot play)',
    check: -> { all_tracks.any? { |t| formats[t['format']] && formats[t['format']]['phone_playable'] == false } } },
  { key: 'cover-embedded', source: 'design',
    wording: 'Embedded cover',
    check: -> { any_track.call { |t| !t['embedded_cover'].nil? } } },
  { key: 'cover-folder-cover-jpg', source: 'design',
    wording: 'folder `cover.jpg`',
    check: -> { albums.any? { |al| al['folder_cover'] && art_by_id[al['folder_cover']] && art_by_id[al['folder_cover']]['file'] == 'cover.jpg' } } },
  { key: 'cover-none', source: 'design',
    wording: 'and no cover',
    check: -> { albums.any? { |al| al['folder_cover'].nil? && tracks_by_album[al['id']].all? { |t| t['embedded_cover'].nil? } } } },
  { key: 'lyrics-embedded', source: 'design',
    wording: 'Embedded lyrics',
    check: -> { any_track.call { |t| a_hash?(t['lyrics']) && t['lyrics']['sources'].include?('embedded') } } },
  { key: 'lyrics-lrc-with-timings', source: 'design',
    wording: 'an `.lrc` file with timings',
    check: -> { any_track.call { |t| a_hash?(t['lyrics']) && t['lyrics']['sources'].include?('lrc') } } },
  { key: 'lyrics-txt', source: 'design',
    wording: 'a `.txt` file',
    check: -> { any_track.call { |t| a_hash?(t['lyrics']) && t['lyrics']['sources'].include?('txt') } } },
  { key: 'replay-gain-tags', source: 'design',
    wording: 'Replay-gain tags on some tracks',
    check: -> { any_track.call { |t| !t['replay_gain'].nil? } } },
  { key: 'track-12-minutes', source: 'plan',
    wording: 'One 12-minute track (task: one track over 10 minutes)',
    check: -> { any_track.call { |t| t['duration_s'] == 720 } } },
  { key: 'song-at-library-root', source: 'design',
    wording: 'One song at the library root',
    check: -> { any_track.call { |t| !t['path'].include?('/') } } },
  { key: 'folder-of-600-one-second-tracks', source: 'design',
    wording: 'A folder of 600 one-second tracks',
    check: -> { gfolders.any? { |g| g['count'] == 600 && g['duration_s'] == 1 } } },
  { key: 'playlist-with-duplicate-entry', source: 'design',
    wording: 'Playlist files: one with a duplicate entry',
    check: -> { playlists.any? { |p| a_list?(p['entries']) && p['entries'].uniq.size < p['entries'].size && p['delivery'].include?('file') } } },
  { key: 'playlist-navidrome-smart-nsp', source: 'design',
    wording: 'a Navidrome smart playlist (`.nsp`)',
    check: -> { playlists.any? { |p| p['kind'] == 'smart' && p['delivery'] == ['nsp'] } } },
  { key: 'playlist-600-songs', source: 'design',
    wording: 'a 600-song playlist through the proxy (F-07)',
    check: -> { playlists.any? { |p| playlist_entry_counts[p['id']] == 600 } } }
].freeze

REQUIRED_CASES.each do |c|
  ids = cases_map[c[:key]]
  if ids.nil?
    err("cases: required case '#{c[:key]}' (#{c[:source]}: #{c[:wording]}) is missing from spec.yaml 'cases'")
  elsif !a_list?(ids) || ids.empty?
    err("cases: '#{c[:key]}' must list at least one spec id")
  else
    ids.each { |id| err("cases: '#{c[:key]}' refers to unknown id '#{id}'") unless registry.key?(id) }
  end
  ok = begin
    c[:check].call
  rescue StandardError => e
    err("cases: check for '#{c[:key]}' failed to run: #{e.message}")
    true
  end
  err("cases: nothing in the data satisfies required case '#{c[:key]}' (#{c[:source]}: #{c[:wording]})") unless ok
end
cases_map.each_key { |k| err("cases: '#{k}' is not a known case key (add it to REQUIRED_CASES in check-spec.rb if it is new)") unless REQUIRED_CASES.any? { |c| c[:key] == k } || k.start_with?('extra-') }

# ---------------------------------------------------------------------------
# 9. expected.yaml
# ---------------------------------------------------------------------------
computed = {
  'tracks' => { 'curated' => curated.size, 'generated' => all_tracks.size - curated.size, 'total' => all_tracks.size },
  'albums' => albums.size,
  'artists' => {
    'total' => artists.size,
    'album_artists' => albums.flat_map { |a| a['album_artists'] }.uniq.size,
    'track_only' => artists.size - albums.flat_map { |a| a['album_artists'] }.uniq.size
  },
  'playlists' => playlists.size,
  'tracks_by_format' => all_tracks.group_by { |t| t['format'] }.map { |k, v| [k, v.size] }.sort.to_h,
  'genres_distinct' => all_tracks.flat_map { |t| t['genres'] }.uniq.size,
  'decades' => years.map { |y| (y / 10) * 10 }.uniq.sort,
  'albums_song_count' => albums.map { |a| [a['id'], tracks_by_album[a['id']].size] }.to_h,
  'playlist_entries' => playlist_entry_counts.sort.to_h
}

def compare_counts(expected, actual, path, out)
  if actual.is_a?(Hash)
    unless expected.is_a?(Hash)
      out << "expected: counts.#{path} must be a mapping with keys #{actual.keys.sort.inspect}"
      return
    end
    (actual.keys - expected.keys).each { |k| out << "expected: counts.#{path}.#{k} is missing (spec.yaml gives #{actual[k].inspect})" }
    (expected.keys - actual.keys).each { |k| out << "expected: counts.#{path}.#{k} does not exist in spec.yaml" }
    (actual.keys & expected.keys).each { |k| compare_counts(expected[k], actual[k], "#{path}.#{k}", out) }
  elsif expected != actual
    out << "expected: counts.#{path} is #{expected.inspect} but spec.yaml gives #{actual.inspect}"
  end
end

if File.exist?(EXPECTED_PATH)
  expected = load_yaml(EXPECTED_PATH)
  if !a_hash?(expected)
    err("expected: top level must be a mapping")
  else
    %w[expected_version dataset_version counts independent count_adjustments per_server].each do |k|
      err("expected: missing top-level section '#{k}'") unless expected.key?(k)
    end
    err("expected: expected_version must be a positive integer") unless expected['expected_version'].is_a?(Integer) && expected['expected_version'] > 0
    if expected['dataset_version'] != spec_version
      err("expected: dataset_version #{expected['dataset_version'].inspect} differs from spec.yaml dataset.version #{spec_version.inspect}")
    end

    count_errors = []
    compare_counts(expected['counts'], computed, 'counts', count_errors) if expected.key?('counts')
    count_errors.each { |m| err(m.sub('counts.counts', 'counts')) }

    check_ids = lambda do |ids, where|
      if a_list?(ids)
        ids.each { |id| err("#{where}: refers to unknown spec id '#{id}'") unless registry.key?(id) }
      else
        err("#{where}: spec_ids must be a list")
      end
    end

    cite_ok = lambda do |cite, server_file, where|
      cites = Array(cite)
      if cites.empty? || !cites.all? { |c| c.is_a?(String) }
        err("#{where}: evidence must be a string or a list of strings")
        next
      end
      cites.each do |c|
        err("#{where}: evidence '#{c}' must start with #{server_file}") unless c.start_with?(server_file)
        err("#{where}: evidence '#{c}' must name a line (lines N) or a section (section N)") unless c =~ /(lines? \d|section \d)/
      end
    end

    seen_entry_ids = {}
    check_entry = lambda do |e, server, where|
      unless a_hash?(e)
        err("#{where}: must be a mapping")
        next
      end
      %w[id topic spec_ids status expectation].each { |k| err("#{where}: missing '#{k}'") unless e.key?(k) }
      if seen_entry_ids.key?(e['id'])
        err("#{where}: id '#{e['id']}' already used at #{seen_entry_ids[e['id']]}")
      else
        seen_entry_ids[e['id']] = where
      end
      check_ids.call(e['spec_ids'], where) if e.key?('spec_ids')
      unless STATUSES.include?(e['status'])
        err("#{where}: status '#{e['status']}' must be one of #{STATUSES.join(', ')}")
        next
      end
      case e['status']
      when 'unknown'
        err("#{where}: an unknown behaviour must say what will settle it (settled_by)") unless nonempty_string?(e['settled_by'])
        cite_ok.call(e['evidence'], SERVERS[server], where) unless e['evidence'].nil?
      when 'observed'
        err("#{where}: an observed behaviour must name the live run that measured it (observed_in)") unless nonempty_string?(e['observed_in'])
        cite_ok.call(e['evidence'], SERVERS[server], where) unless e['evidence'].nil?
      else
        cite_ok.call(e['evidence'], SERVERS[server], where)
      end
    end

    # Server-independent expectations
    if a_list?(expected['independent'])
      expected['independent'].each_with_index do |e, i|
        where = "expected: independent[#{i}]"
        unless a_hash?(e)
          err("#{where}: must be a mapping")
          next
        end
        %w[id statement spec_ids evidence].each { |k| err("#{where}: missing '#{k}'") unless e.key?(k) }
        if seen_entry_ids.key?(e['id'])
          err("#{where}: id '#{e['id']}' already used at #{seen_entry_ids[e['id']]}")
        else
          seen_entry_ids[e['id']] = where
        end
        check_ids.call(e['spec_ids'], where) if e.key?('spec_ids')
        # evidence: one citation per server, or the word "spec" when the statement is a fact of spec.yaml itself
        ev = e['evidence']
        if ev == 'spec'
          next
        elsif a_hash?(ev) && ev.keys.sort == SERVERS.keys.sort
          SERVERS.each { |s, file| cite_ok.call(ev[s], file, "#{where} (#{s})") }
        else
          err("#{where}: evidence must be 'spec' or a mapping with one citation for each of #{SERVERS.keys.join(', ')}")
        end
      end
    else
      err("expected: independent must be a list")
    end

    # Per-server differences
    if a_hash?(expected['per_server'])
      (SERVERS.keys - expected['per_server'].keys).each { |s| err("expected: per_server.#{s} is missing") }
      (expected['per_server'].keys - SERVERS.keys).each { |s| err("expected: per_server.#{s} is not one of the five target servers (#{SERVERS.keys.join(', ')})") }
      SERVERS.each_key do |s|
        list = expected['per_server'][s]
        next if list.nil?
        if !a_list?(list) || list.empty?
          err("expected: per_server.#{s} must be a non-empty list")
          next
        end
        list.each_with_index { |e, i| check_entry.call(e, s, "expected: per_server.#{s}[#{i}]") }
      end
    else
      err("expected: per_server must be a mapping keyed by server")
    end

    # Count adjustments
    if a_hash?(expected['count_adjustments'])
      (SERVERS.keys - expected['count_adjustments'].keys).each { |s| err("expected: count_adjustments.#{s} is missing") }
      (expected['count_adjustments'].keys - SERVERS.keys).each { |s| err("expected: count_adjustments.#{s} is not one of the five target servers") }
      SERVERS.each do |s, file|
        adj = expected['count_adjustments'][s]
        next if adj.nil?
        %w[albums songs].each do |kind|
          where = "expected: count_adjustments.#{s}.#{kind}"
          block = a_hash?(adj) ? adj[kind] : nil
          unless a_hash?(block) && block.key?('documented_delta') && a_list?(block['components'])
            err("#{where}: needs documented_delta and a components list")
            next
          end
          sum = 0
          block['components'].each_with_index do |c, i|
            cw = "#{where}.components[#{i}]"
            unless a_hash?(c)
              err("#{cw}: must be a mapping")
              next
            end
            check_ids.call([c['spec_id']], cw)
            if c['delta'] == 'unknown'
              err("#{cw}: delta 'unknown' needs status 'unknown'") unless c['status'] == 'unknown'
              err("#{cw}: an unknown delta must say what will settle it (settled_by)") unless nonempty_string?(c['settled_by'])
            elsif c['delta'].is_a?(Integer)
              err("#{cw}: a numeric delta needs status 'documented', 'none-documented' or 'observed'") unless %w[documented none-documented observed].include?(c['status'])
              if c['status'] == 'observed'
                err("#{cw}: an observed delta must name the live run that measured it (observed_in)") unless nonempty_string?(c['observed_in'])
                cite_ok.call(c['evidence'], file, cw) unless c['evidence'].nil?
              else
                cite_ok.call(c['evidence'], file, cw)
              end
              sum += c['delta']
            else
              err("#{cw}: delta must be an integer or 'unknown'")
            end
          end
          err("#{where}: documented_delta is #{block['documented_delta'].inspect} but the numeric components add up to #{sum}") unless block['documented_delta'] == sum
        end
      end
    else
      err("expected: count_adjustments must be a mapping keyed by server")
    end
  end
else
  err("expected: file not found: #{EXPECTED_PATH}")
end

# ---------------------------------------------------------------------------
# Result
# ---------------------------------------------------------------------------
if $errors.empty?
  puts "OK: #{SPEC_PATH}"
  puts "    dataset version #{spec_version}: #{computed['tracks']['total']} tracks " \
       "(#{computed['tracks']['curated']} specified + #{computed['tracks']['generated']} generated), " \
       "#{computed['albums']} albums, #{computed['artists']['total']} artists, #{computed['playlists']} playlists"
  puts "    #{REQUIRED_CASES.size} required cases present; expected.yaml consistent (#{EXPECTED_PATH})"
  exit 0
else
  $errors.each { |m| puts "ERROR: #{m}" }
  puts "FAILED: #{$errors.size} error#{$errors.size == 1 ? '' : 's'} (#{SPEC_PATH})"
  exit 1
end
