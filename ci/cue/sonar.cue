package ci

import (
	shared "github.com/pyrlyn/ci/steps"
)

// Called by ci.yml after the Linux tests.
workflows: sonar: {
	name: "SonarQube Cloud"
	on: workflow_call: secrets: SONAR_TOKEN: {
		// Pull requests from forks and Dependabot do not get it; the job skips them.
		required: false
	}
	permissions: contents: "read"
	jobs: sonar: {
		if:                "github.repository == 'pyrlyn/kwa' && github.actor != 'dependabot[bot]' && (github.event_name != 'pull_request' || (github.event.pull_request.head.repo.full_name == github.repository && github.event.pull_request.user.login != 'dependabot[bot]'))"
		"runs-on":         "ubuntu-24.04"
		"timeout-minutes": 15
		steps: [{
			uses: shared.#Actions.checkout.ref
			with: {
				"fetch-depth":         0
				"persist-credentials": false
			}
		}, {
			name: "SonarQube Cloud analysis"
			uses: shared.#Actions.sonar.ref
			env: SONAR_TOKEN: "${{ secrets.SONAR_TOKEN }}"
		}]
	}
}
