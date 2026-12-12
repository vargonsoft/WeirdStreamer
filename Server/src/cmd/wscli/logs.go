package main

import (
	"bufio"
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"sort"
	"strconv"
	"strings"
	"time"

	"github.com/weirdstreamer/server/internal/config"
)

const (
	defaultLogLines = 100
	systemdUnit     = "weirdstreamer" // setup.sh's service
)

const logsUsage = `Usage: wscli logs [server|auth|access] [--lines N] [--hours H]

Prints the end of one of the server's logs (default: server, the last 100 lines).
  server   everything the server prints: the systemd journal (Linux service), var/server.out
           (macOS service) or the server-*.log files in server.logsPath (live.sh, Windows
           service); whichever was written last
  auth     sign-ins and refused tokens (auth.log in server.logsPath)
  access   a line per request (access.log in server.logsPath)
  --lines N, -n N   the last N lines (with --hours, at most N of that time)
  --hours H         the lines of the last H hours (0.5 for half an hour)`

// handleLogsCommand is `wscli logs`: the last lines or hours of the server's own log, auth.log or
// access.log, from wherever this install keeps it, so a bug report can carry them.
func handleLogsCommand(args []string, configPath string) {
	which := "server"
	if len(args) > 0 && !strings.HasPrefix(args[0], "-") {
		which, args = args[0], args[1:]
	}
	fs := flag.NewFlagSet("logs", flag.ContinueOnError)
	fs.SetOutput(io.Discard)
	lines := fs.Int("lines", 0, "")
	fs.IntVar(lines, "n", 0, "")
	hours := fs.Float64("hours", 0, "")
	if err := fs.Parse(args); err != nil || fs.NArg() > 0 || *lines < 0 || *hours < 0 {
		if errors.Is(err, flag.ErrHelp) {
			fmt.Println(logsUsage)
			os.Exit(0)
		}
		fmt.Fprintln(os.Stderr, logsUsage)
		os.Exit(1)
	}
	max, cutoff := *lines, time.Time{}
	if *hours > 0 {
		cutoff = time.Now().Add(-time.Duration(*hours * float64(time.Hour)))
	} else if max == 0 {
		max = defaultLogLines
	}

	logsPath := config.GlobalConfig.Server.LogsPath
	var (
		out  []string
		from string
		err  error
	)
	switch which {
	case "auth", "access":
		if logsPath == "" {
			fmt.Fprintf(os.Stderr, "server.logsPath isn't set in %s, so the server keeps no %s.log.\n", configPath, which)
			os.Exit(1)
		}
		base := filepath.Join(logsPath, which+".log")
		files := rotatedFiles(base)
		if len(files) == 0 {
			fmt.Fprintf(os.Stderr, "There's no %s yet.\n", base)
			os.Exit(1)
		}
		parse := parseServerTime
		if which == "access" {
			parse = parseAccessTime
		}
		from = base
		out, err = collectLogs(files, parse, cutoff, max)
	case "server":
		out, from, err = serverLog(logsPath, configPath, cutoff, max)
	default:
		fmt.Fprintln(os.Stderr, logsUsage)
		os.Exit(1)
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	fmt.Fprintf(os.Stderr, "== %s\n", from)
	w := bufio.NewWriter(os.Stdout)
	for _, l := range out {
		w.WriteString(l)
		w.WriteByte('\n')
	}
	w.Flush()
}

// serverLog reads the server's own output from the source written to last: the journal of the
// systemd service, the launchd service's var/server.out beside config.yml, or the server-*.log
// files (one per start) that live.sh and the Windows service write in logsPath.
func serverLog(logsPath, configPath string, cutoff time.Time, max int) ([]string, string, error) {
	var files []string
	var filesTime time.Time
	if logsPath != "" {
		files, _ = filepath.Glob(filepath.Join(logsPath, "server-*.log"))
		sort.Strings(files) // by start time: the names sort as their dates
		if len(files) > 0 {
			filesTime = modTime(files[len(files)-1])
		}
	}
	out := filepath.Join(filepath.Dir(configPath), "var", "server.out")
	outTime := modTime(out)

	journal := runtime.GOOS == "linux" && fileExists("/etc/systemd/system/"+systemdUnit+".service")
	var journalTime time.Time
	if journal {
		journalTime = lastJournalEntry()
	}

	switch {
	case journal && !journalTime.Before(filesTime) && !journalTime.Before(outTime):
		lines, err := readJournal(cutoff, max)
		return lines, "journalctl -u " + systemdUnit, err
	case !outTime.IsZero() && !outTime.Before(filesTime):
		lines, err := collectLogs([]string{out}, parseServerTime, cutoff, max)
		return lines, out, err
	case len(files) > 0:
		lines, err := collectLogs(files, parseServerTime, cutoff, max)
		return lines, filepath.Join(logsPath, "server-*.log"), err
	case journal: // nothing else: its error says why it can't be read
		lines, err := readJournal(cutoff, max)
		return lines, "journalctl -u " + systemdUnit, err
	}
	if logsPath == "" {
		return nil, "", fmt.Errorf("No server log found: server.logsPath isn't set in %s, and no service writes one here.", configPath)
	}
	return nil, "", fmt.Errorf("No server log found in %s.", logsPath)
}

// lastJournalEntry is when the service last wrote to the journal; zero if it can't be read.
func lastJournalEntry() time.Time {
	b, err := exec.Command("journalctl", "-u", systemdUnit, "-n", "1", "-o", "short-unix", "-q", "--no-pager").Output()
	if err != nil {
		return time.Time{}
	}
	f := strings.Fields(string(b))
	if len(f) == 0 {
		return time.Time{}
	}
	secs, err := strconv.ParseFloat(f[0], 64)
	if err != nil {
		return time.Time{}
	}
	return time.Unix(0, int64(secs*float64(time.Second)))
}

// readJournal asks journalctl for the service's lines. -o cat: the server's lines carry their
// own time.
func readJournal(cutoff time.Time, max int) ([]string, error) {
	args := []string{"-u", systemdUnit, "-o", "cat", "--no-pager"}
	if !cutoff.IsZero() {
		args = append(args, "--since", cutoff.Format("2006-01-02 15:04:05"))
	}
	if max > 0 {
		args = append(args, "-n", strconv.Itoa(max))
	}
	cmd := exec.Command("journalctl", args...)
	cmd.Stderr = os.Stderr // e.g. that this user can't read the system journal
	b, err := cmd.Output()
	if err != nil {
		return nil, fmt.Errorf("journalctl: %v (run it as the server's user, root, or a member of systemd-journal)", err)
	}
	s := strings.TrimRight(string(b), "\n")
	if s == "" {
		return nil, nil
	}
	return strings.Split(s, "\n"), nil
}

// rotatedFiles are base and its older copies (base.1 newest … base.5), oldest first.
func rotatedFiles(base string) []string {
	var files []string
	for i := 9; i >= 1; i-- {
		if f := base + "." + strconv.Itoa(i); fileExists(f) {
			files = append(files, f)
		}
	}
	if fileExists(base) {
		files = append(files, base)
	}
	return files
}

// collectLogs returns the lines of files (oldest first) written since cutoff (zero: any time),
// the last max of them (0: all). Files written to last before cutoff aren't read.
func collectLogs(files []string, parse func(string) time.Time, cutoff time.Time, max int) ([]string, error) {
	var out []string
	for i := len(files) - 1; i >= 0; i-- {
		if !cutoff.IsZero() && modTime(files[i]).Before(cutoff) {
			break // this one and the older ones end before cutoff
		}
		keep := 0
		if max > 0 {
			keep = max - len(out)
		}
		lines, err := readLogFile(files[i], parse, cutoff, keep)
		if err != nil {
			return nil, err
		}
		out = append(lines, out...)
		if max > 0 && len(out) >= max {
			break
		}
	}
	return out, nil
}

// readLogFile returns the lines of path written since cutoff (zero: any), only the last keep of
// them (0: all). A line without a time of its own (ffmpeg's output, a panic's stack) has the time
// of the line before it; before any, the start time in a server-<start time>.log name.
func readLogFile(path string, parse func(string) time.Time, cutoff time.Time, keep int) ([]string, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	t := startFromName(path)
	var out []string
	r := bufio.NewReaderSize(f, 64<<10)
	for {
		line, err := r.ReadString('\n')
		if line != "" {
			line = strings.TrimRight(line, "\r\n")
			if lt := parse(line); !lt.IsZero() {
				t = lt
			}
			if cutoff.IsZero() || !t.Before(cutoff) {
				out = append(out, line)
				if keep > 0 && len(out) > 2*keep { // trim now and then, not on every line
					out = append(out[:0], out[len(out)-keep:]...)
				}
			}
		}
		if err == io.EOF {
			break
		}
		if err != nil {
			return nil, err
		}
	}
	if keep > 0 && len(out) > keep {
		out = out[len(out)-keep:]
	}
	return out, nil
}

// parseServerTime is the time a log.LstdFlags line starts with ("2006/01/02 15:04:05", local
// time), after any "[TAG] " prefixes; zero if it has none.
func parseServerTime(line string) time.Time {
	s := line
	for i := 0; i < 3 && strings.HasPrefix(s, "["); i++ {
		end := strings.Index(s, "] ")
		if end < 0 {
			break
		}
		s = s[end+2:]
	}
	if len(s) < 19 {
		return time.Time{}
	}
	t, err := time.ParseInLocation("2006/01/02 15:04:05", s[:19], time.Local)
	if err != nil {
		return time.Time{}
	}
	return t
}

// parseAccessTime is the time in an access.log line (combined format: [02/Jan/2006:15:04:05 -0700]).
func parseAccessTime(line string) time.Time {
	i := strings.Index(line, " [")
	if i < 0 || len(line) < i+2+26 {
		return time.Time{}
	}
	t, err := time.Parse("02/Jan/2006:15:04:05 -0700", line[i+2:i+2+26])
	if err != nil {
		return time.Time{}
	}
	return t
}

// startFromName is the start time in a server-2006-01-02_150405.log name; zero for other names.
func startFromName(path string) time.Time {
	name := filepath.Base(path)
	if !strings.HasPrefix(name, "server-") || !strings.HasSuffix(name, ".log") {
		return time.Time{}
	}
	t, err := time.ParseInLocation("2006-01-02_150405", strings.TrimSuffix(strings.TrimPrefix(name, "server-"), ".log"), time.Local)
	if err != nil {
		return time.Time{}
	}
	return t
}

func modTime(path string) time.Time {
	fi, err := os.Stat(path)
	if err != nil {
		return time.Time{}
	}
	return fi.ModTime()
}

func fileExists(path string) bool {
	_, err := os.Stat(path)
	return err == nil
}
