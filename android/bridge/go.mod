module github.com/Andrew05213/applemusic_downloader/androidbridge

go 1.25.0

require github.com/Andrew05213/applemusic_downloader v0.0.0

require (
	github.com/Eyevinn/mp4ff v0.46.0 // indirect
	github.com/grafov/m3u8 v0.11.1 // indirect
	github.com/mitchellh/colorstring v0.0.0-20190213212951-d06e56a500db // indirect
	github.com/rivo/uniseg v0.4.7 // indirect
	github.com/schollz/progressbar/v3 v3.14.6 // indirect
	golang.org/x/sys v0.31.0 // indirect
	golang.org/x/term v0.28.0 // indirect
	gopkg.in/yaml.v3 v3.0.1 // indirect
)

replace github.com/Andrew05213/applemusic_downloader => ./upstream/apple-music-downloader
