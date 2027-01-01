package tunnel

import (
	"errors"
	"fmt"
	"time"

	"github.com/metacubex/mihomo/constant/provider"
	"github.com/metacubex/mihomo/log"
	"github.com/metacubex/mihomo/tunnel"
)

var ErrInvalidType = errors.New("invalid type")

type Provider struct {
	Name        string `json:"name"`
	VehicleType string `json:"vehicleType"`
	Type        string `json:"type"`
	UpdatedAt   int64  `json:"updatedAt"`
}

type UpdatableProvider interface {
	UpdatedAt() time.Time
}

func appendProviders[P provider.Provider](backing []Provider, result []*Provider, m map[string]P) ([]Provider, []*Provider) {
	for _, p := range m {
		if p.VehicleType() == provider.Compatible {
			continue
		}
		var updatedAt int64
		if s, ok := any(p).(UpdatableProvider); ok {
			updatedAt = s.UpdatedAt().UnixMilli()
		}
		backing = append(backing, Provider{
			Name:        p.Name(),
			VehicleType: p.VehicleType().String(),
			Type:        p.Type().String(),
			UpdatedAt:   updatedAt,
		})
		result = append(result, &backing[len(backing)-1])
	}
	return backing, result
}

func countActiveProviders[P provider.Provider](m map[string]P) int {
	n := 0
	for _, p := range m {
		if p.VehicleType() != provider.Compatible {
			n++
		}
	}
	return n
}

func QueryProviders() []*Provider {
	r := tunnel.RuleProviders()
	p := tunnel.Providers()
	count := countActiveProviders(r) + countActiveProviders(p)
	if count == 0 {
		return []*Provider{}
	}
	backing := make([]Provider, 0, count)
	result := make([]*Provider, 0, count)
	backing, result = appendProviders(backing, result, r)
	_, result = appendProviders(backing, result, p)
	return result
}

func UpdateProvider(t string, name string) error {
	err := ErrInvalidType

	switch t {
	case "Rule":
		p := tunnel.RuleProviders()[name]
		if p == nil {
			return fmt.Errorf("%s not found", name)
		}

		err = p.Update()
	case "Proxy":
		p := tunnel.Providers()[name]
		if p == nil {
			return fmt.Errorf("%s not found", name)
		}

		err = p.Update()
	}

	if err != nil {
		log.Warnln("Updating provider %s: %s", name, err.Error())
	}

	return err
}
