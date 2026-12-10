// Package policy holds the owner's limits for agents. They are read from config.json in the config directory on
// the computer, never from the agent, and the phone-side server enforces them.
package policy

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"slices"

	"github.com/jbaehova/pua-android/internal/store"
)

// defaultBlocked lists banking, payment, wallet, password and authenticator apps. They are blocked unless the
// owner allows them.
var defaultBlocked = []string{
	// Korea: banks, cards, pay, securities, crypto
	"viva.republica.toss",
	"com.kbstar.kbbank",
	"com.kbstar.liivbank",
	"com.kbcard.cxh.appcard",
	"com.kakaobank.channel",
	"com.kakaopay.app",
	"com.naverfin.payapp",
	"com.shinhan.sbanking",
	"com.shcard.smartpay",
	"com.wooribank.smart.npib",
	"com.wooricard.smartapp",
	"com.hanabank.ebk.channel.android.hananbank",
	"com.hanaskcard.paycla",
	"nh.smart.banking",
	"nh.smart.nhallonepay",
	"com.ibk.android.ionebank",
	"com.kbankwith.smartbank",
	"kr.co.samsungcard.mpocket",
	"com.hyundaicard.appcard",
	"com.lottecard.appcard",
	"kr.co.citibank.citimobile",
	"com.epost.psf.sdsi",
	"com.kiwoom.heromts",
	"com.miraeasset.trade",
	"com.samsungpop.android.mpop",
	"com.dunamu.exchange",
	"com.btckorea.bithumb",
	// Wallets and payment
	"com.samsung.android.spay",
	"com.samsung.android.samsungpass",
	"com.google.android.apps.walletnfcrel",
	"com.paypal.android.p2pmobile",
	// Passwords and one-time codes
	"com.onepassword.android",
	"com.x8bit.bitwarden",
	"com.lastpass.lpandroid",
	"com.google.android.apps.authenticator2",
	"com.azure.authenticator",
}

// messaging lists apps where a "Send" button sends a message to someone.
var messaging = []string{
	"com.kakao.talk",
	"com.samsung.android.messaging",
	"com.google.android.apps.messaging",
	"org.telegram.messenger",
	"com.whatsapp",
	"jp.naver.line.android",
	"com.facebook.orca",
	"com.instagram.android",
	"com.discord",
	"com.Slack",
}

// Policy is what the host sends to the phone-side server's "policy" method on every connection.
type Policy struct {
	BlockedPackages   []string `json:"blockedPackages"`
	MessagingPackages []string `json:"messagingPackages"`
	// AllowSendIn lists chat titles where the agent may tap Send.
	AllowSendIn []string `json:"allowSendIn"`
	// AllowRisky lets the agent tap payment, order and transfer buttons.
	AllowRisky bool `json:"allowRisky"`
}

// configFile is the owner's config.json.
type configFile struct {
	// AllowApps removes packages from the default block list.
	AllowApps []string `json:"allowApps"`
	// BlockApps adds packages to the block list.
	BlockApps   []string `json:"blockApps"`
	AllowSendIn []string `json:"allowSendIn"`
	// MessagingApps adds packages where Send and Enter are checked against AllowSendIn: a messenger the built-in
	// list does not know.
	MessagingApps []string `json:"messagingApps"`
	AllowRisky    bool     `json:"allowRisky"`
}

// ConfigPath is $PUA_ANDROID_CONFIG, else config.json in store.ConfigDir().
func ConfigPath() string {
	if p := os.Getenv("PUA_ANDROID_CONFIG"); p != "" {
		return p
	}
	return filepath.Join(store.ConfigDir(), "config.json")
}

// Load reads the config file (keys allowApps, blockApps, allowSendIn, messagingApps, allowRisky) over the built-in defaults.
// A missing file gives the defaults. A file that cannot be read or parsed also gives the defaults here; use Read
// to tell the owner about it, since their own blocks would otherwise be dropped without a word.
func Load() Policy {
	p, _ := Read()
	return p
}

// Read is Load, plus an error when the config file exists but cannot be read or is not valid JSON. The returned
// policy is then the built-in defaults.
func Read() (Policy, error) {
	var cfg configFile
	var problem error
	data, err := os.ReadFile(ConfigPath())
	switch {
	case err == nil:
		if err := json.Unmarshal(data, &cfg); err != nil {
			cfg = configFile{}
			problem = fmt.Errorf("%s is not valid JSON: %v", ConfigPath(), err)
		}
	case !os.IsNotExist(err):
		problem = fmt.Errorf("cannot read %s: %v", ConfigPath(), err)
	}
	return build(cfg), problem
}

func build(cfg configFile) Policy {
	allow := make(map[string]bool, len(cfg.AllowApps))
	for _, p := range cfg.AllowApps {
		allow[p] = true
	}
	seen := make(map[string]bool)
	blocked := make([]string, 0, len(defaultBlocked)+len(cfg.BlockApps))
	for _, list := range [][]string{defaultBlocked, cfg.BlockApps} {
		for _, p := range list {
			if p == "" || allow[p] || seen[p] {
				continue
			}
			seen[p] = true
			blocked = append(blocked, p)
		}
	}

	sendIn := cfg.AllowSendIn
	if sendIn == nil {
		sendIn = []string{}
	}
	chatApps := append([]string(nil), messaging...)
	for _, p := range cfg.MessagingApps {
		if p != "" && !slices.Contains(chatApps, p) {
			chatApps = append(chatApps, p)
		}
	}
	return Policy{
		BlockedPackages:   blocked,
		MessagingPackages: chatApps,
		AllowSendIn:       sendIn,
		AllowRisky:        cfg.AllowRisky,
	}
}
